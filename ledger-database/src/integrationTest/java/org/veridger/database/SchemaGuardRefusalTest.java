// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * SCH-010: an application with the startup guard ({@code LedgerSchemaGuardConfiguration}, which the MCP server and the admin
 * web import) does not start on a schema that has a pending (unapplied) file or a FAILED row, and the refused start writes
 * nothing to the old schema: the history and the tables are what they were.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class SchemaGuardRefusalTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final String ONE = "CREATE TABLE t_one (id INTEGER NOT NULL, note VARCHAR(50), "
            + "CONSTRAINT pk_t_one PRIMARY KEY (id));\n";
    private static final String TWO = "CREATE TABLE t_two (id INTEGER NOT NULL, CONSTRAINT pk_t_two PRIMARY KEY (id));\n";
    private static final String THREE = "CREATE TABLE t_three (id INTEGER NOT NULL, "
            + "CONSTRAINT pk_t_three PRIMARY KEY (id));\n";
    private static final String BROKEN_THREE = """
            CREATE TABLE t_half (id INTEGER NOT NULL);
            INSERT INTO no_such_table (id) VALUES (1);
            """;

    @TempDir
    Path temp;

    private DataSource pool;
    private String schema;
    private final TestClock clock = new TestClock(T0);
    private int directories;

    @BeforeEach
    void setUp(Databases databases) {
        TestSchema created = databases.newSchema();
        schema = created.name();
        pool = created.dataSource();
    }

    private Path files(Map<String, String> content) {
        try {
            Path dir = Files.createDirectories(temp.resolve("d" + directories++));
            for (var entry : content.entrySet()) {
                Files.writeString(dir.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private SchemaMigrator migrator(Path dir) {
        return TestSchemaServices.migrator(pool, new SchemaProperties(dir.toUri().toString(), true, null), clock);
    }

    private List<Row> history() {
        return TestSchemaServices.history(pool).rows();
    }

    private List<String> tables() {
        return JdbcClient.create(pool).sql("SELECT table_name FROM information_schema.tables WHERE table_schema = :schema "
                + "ORDER BY table_name").param("schema", schema).query(String.class).list();
    }

    private ConfigurableApplicationContext startApplication(Path dir) {
        return new SpringApplicationBuilder(LedgerSchemaGuardConfiguration.class).web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "logging.level.root=WARN",
                        "ledger.schema.location=" + dir.toUri(), "ledger.schema.require-utc=false")
                .initializers(context -> {
                    context.getBeanFactory().registerSingleton("dataSource", pool);
                    context.getBeanFactory().registerSingleton("jdbcClient", JdbcClient.create(pool));
                    context.getBeanFactory().registerSingleton("clock", clock);
                }).run();
    }

    @DisplayName("SCH-010: a pending file makes the start fail with SCHEMA_PENDING naming the version and the file, and the old schema has no new table, no new history row and no changed row")
    @Test
    void sch010_pendingFileRefusesTheStartAndWritesNothing() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        migrator(two).migrate();
        JdbcClient.create(pool).sql("INSERT INTO t_one (id, note) VALUES (1, 'kept')").update();
        List<Row> historyBefore = history();
        List<String> tablesBefore = tables();
        Path three = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));

        assertThatThrownBy(() -> startApplication(three)).isInstanceOf(BeanCreationException.class)
                .hasStackTraceContaining("SCHEMA_PENDING [3, V3__three.sql]");

        assertThat(history()).isEqualTo(historyBefore);
        assertThat(tables()).isEqualTo(tablesBefore).doesNotContain("t_three");
        assertThat(JdbcClient.create(pool).sql("SELECT note FROM t_one WHERE id = 1").query(String.class).single())
                .isEqualTo("kept");
        assertThat(JdbcClient.create(pool).sql("SELECT COUNT(*) FROM t_one").query(Integer.class).single()).isEqualTo(1);
    }

    @DisplayName("SCH-010: a FAILED row makes the start fail with SCHEMA_RECORDED_FAILED; the refused start changes neither the history nor the tables")
    @Test
    void sch010_failedRowRefusesTheStartAndWritesNothing() {
        Map<String, String> broken = Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", BROKEN_THREE);
        Path brokenDir = files(broken);
        Throwable migration = catchThrowable(() -> migrator(brokenDir).migrate());
        assertThat(migration).as("the migration of the broken file fails").isNotNull();
        List<Row> historyBefore = history();
        List<String> tablesBefore = tables();
        assertThat(historyBefore).anyMatch(row -> row.version() == 3 && row.outcome() == Outcome.FAILED);

        assertThatThrownBy(() -> startApplication(brokenDir)).isInstanceOf(BeanCreationException.class)
                .hasStackTraceContaining("SCHEMA_RECORDED_FAILED [3, V3__three.sql]");

        assertThat(history()).isEqualTo(historyBefore);
        assertThat(tables()).isEqualTo(tablesBefore);
    }
}
