// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.ReleaseLine;
import org.veridger.database.schema.SchemaHistory;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The mark of the release line on the PostgreSQL of the test PC, one schema per test: a migration of this release that completes
 * leaves one row of {@code schema_history} for the last schema version with the script {@code release-line:14.2.2} and that
 * version's digest, whether it applied files or none; a second run adds nothing; and the history stays what the judgement of the
 * history (the same in the releases that end at the same version) and the verifier of the applications accept.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class ReleaseLineMarkTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");
    private static final String MARKS = "SELECT version, attempt, script, outcome FROM schema_history "
            + "WHERE script = 'release-line:14.2.2' ORDER BY attempt";

    @TempDir
    Path temp;

    private DataSource pool;
    private JdbcClient jdbc;
    private int directories;

    @BeforeEach
    void setUp(Databases databases) {
        TestSchema created = databases.newSchema();
        pool = created.dataSource();
        jdbc = JdbcClient.create(pool);
    }

    private static List<MigrationFile> shipped() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
    }

    private SchemaProperties upTo(int last) {
        try {
            Path dir = Files.createDirectories(temp.resolve("d" + directories++));
            for (MigrationFile file : shipped()) {
                if (file.version() <= last) {
                    Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                }
            }
            return new SchemaProperties(dir.toUri().toString(), true, null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private SchemaMigrator migrator(SchemaProperties properties) {
        return TestSchemaServices.migrator(pool, properties, new TestClock(T0));
    }

    private List<String> rows(String sql) {
        return jdbc.sql(sql).query((rs, n) -> rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getString(3) + "|"
                + rs.getString(4)).list();
    }

    /** A schema at V35 as 14.2.1 leaves it: every shipped file applied, no mark. */
    private void asReleasedBefore() {
        migrator(upTo(ReleaseLine.VERSION)).migrate();
        jdbc.sql("DELETE FROM schema_history WHERE script = 'release-line:14.2.2'").update();
    }

    @Test
    @DisplayName("RLM-01: the shipped files on an empty schema end with the mark: one SUCCEEDED row of V35, attempt 2, script release-line:14.2.2, with the digest of V35 and the time of the run")
    void aNewSchemaIsMarked() {
        assertThat(migrator(new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, null)).migrate())
                .hasSize(ReleaseLine.VERSION);

        assertThat(rows(MARKS)).containsExactly("35|2|release-line:14.2.2|SUCCEEDED");
        String v35 = shipped().getLast().digest().hex();
        assertThat(jdbc.sql("SELECT digest FROM schema_history WHERE script = 'release-line:14.2.2'").query(String.class)
                .single()).isEqualTo(v35);
        assertThat(jdbc.sql("SELECT applied_at FROM schema_history WHERE script = 'release-line:14.2.2'")
                .query(java.sql.Timestamp.class).single().toLocalDateTime()).isEqualTo("2026-12-07T09:00:00");
    }

    @Test
    @DisplayName("RLM-02: an upgrade from a 12.x schema (V31) applies V32..V35 and marks the line")
    void anUpgradeFromV31IsMarked() {
        migrator(upTo(31)).migrate();
        assertThat(rows(MARKS)).isEmpty();

        assertThat(migrator(upTo(ReleaseLine.VERSION)).migrate()).containsExactly(32, 33, 34, 35);

        assertThat(rows(MARKS)).containsExactly("35|2|release-line:14.2.2|SUCCEEDED");
    }

    @Test
    @DisplayName("RLM-03: a V35 schema of an earlier 14.x release (no mark) gets the mark from a run that applies nothing; nothing else of the history changes")
    void aCurrentSchemaOfAnEarlierReleaseIsMarkedByANoOpRun() {
        asReleasedBefore();
        List<String> before = rows("SELECT version, attempt, script, outcome FROM schema_history ORDER BY version, attempt");

        assertThat(migrator(upTo(ReleaseLine.VERSION)).migrate()).isEmpty();

        List<String> after = rows("SELECT version, attempt, script, outcome FROM schema_history ORDER BY version, attempt");
        assertThat(after).hasSize(before.size() + 1).containsAll(before);
        assertThat(rows(MARKS)).containsExactly("35|2|release-line:14.2.2|SUCCEEDED");
    }

    @Test
    @DisplayName("RLM-04: a second run adds no row and changes none")
    void aSecondRunChangesNothing() {
        migrator(upTo(ReleaseLine.VERSION)).migrate();
        List<String> before = rows("SELECT version, attempt, script, outcome FROM schema_history ORDER BY version, attempt");

        assertThat(migrator(upTo(ReleaseLine.VERSION)).migrate()).isEmpty();

        assertThat(rows("SELECT version, attempt, script, outcome FROM schema_history ORDER BY version, attempt"))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("RLM-05: a run whose files end before the last version of the release (a step of an upgrade) leaves no mark")
    void aPartialRunIsNotMarked() {
        migrator(upTo(33)).migrate();

        assertThat(rows(MARKS)).isEmpty();
    }

    @Test
    @DisplayName("RLM-06: the marked history is what the releases ending at V35 accept: every file is INTACT for the judgement of the history, the verifier of the applications passes, and the next attempt of V35 comes after the mark")
    void theMarkedHistoryIsIntactForEveryReader() {
        migrator(upTo(ReleaseLine.VERSION)).migrate();
        SchemaHistory history = new SchemaHistory(TestSchemaServices.history(pool).rows());

        for (MigrationFile file : shipped()) {
            assertThat(history.verdictOf(file)).as("V%s", file.version()).isEqualTo(SchemaHistory.Verdict.INTACT);
        }
        assertThat(history.nextAttemptOf(ReleaseLine.VERSION)).isEqualTo(3);
        assertThat(ReleaseLine.isMarked(history.rows())).isTrue();
        assertThatCode(() -> TestSchemaServices.verifier(pool,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, null)).verify()).doesNotThrowAnyException();
    }
}
