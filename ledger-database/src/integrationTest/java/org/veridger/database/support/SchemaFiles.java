// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.TestSql;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Directories of schema files for the tests of the schema migration and of the schema guard, and the guard started on
 * such a directory as the application starts it. And the SQL files of the tests of an upgrade that write or read tables as they
 * were before it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SchemaFiles {

    /** Writes each file of {@code content} (file name to text) into {@code dir} as UTF-8 exactly as given. */
    public static Path write(Path dir, Map<String, String> content) {
        try {
            Path created = Files.createDirectories(dir);
            for (var entry : content.entrySet()) {
                Files.writeString(created.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
            }
            return created;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes the shipped schema files up to version {@code last} into {@code dir}: the files of that release. */
    public static Path shippedUpTo(Path dir, int last) {
        try {
            Path created = Files.createDirectories(dir);
            for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                    SchemaProperties.DEFAULT_LOCATION)) {
                if (file.version() <= last) {
                    Files.writeString(created.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                }
            }
            return created;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The statements of the shipped schema file with the name ending {@code name} that hold {@code part}. */
    public static List<String> statements(String name, String part) {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION).stream()
                .filter(file -> file.fileName().endsWith(name))
                .flatMap(file -> Arrays.stream(file.text().replaceAll("--[^\\n]*", "").split(";")))
                .filter(statement -> statement.contains(part)).toList();
    }

    /**
     * The statements, in their order, of the file {@code name} in {@code migration-seeds}: SQL of a test of an upgrade that names
     * what a later schema file removed, so it is kept apart from the Java sources, whose SQL names the current schema only.
     * A statement ends with {@code ;} and a comment runs from {@code --} to the end of its line, so no literal of a file may
     * hold either of them. The named parameters are bound by the caller.
     */
    public static List<String> seedStatements(String name) {
        try {
            String text = new ClassPathResource("org/veridger/database/migration-seeds/" + name)
                    .getContentAsString(StandardCharsets.UTF_8);
            return Arrays.stream(text.replaceAll("--[^\\n]*", "").split(";")).map(String::strip)
                    .filter(statement -> !statement.isEmpty()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The statement of the file {@code name} in {@code migration-seeds} that holds exactly one ({@link #seedStatements}). */
    public static String seedStatement(String name) {
        List<String> statements = seedStatements(name);
        if (statements.size() != 1) {
            throw new IllegalStateException(name + " holds " + statements.size() + " statements");
        }
        return statements.getFirst();
    }

    /** A migrator of {@code schema} over the schema files at {@code location}, on a clock fixed at {@code at}. */
    public static SchemaMigrator migrator(DataSource dataSource, String schema, String location, Instant at) {
        return TestSchemaServices.migrator(dataSource, new SchemaProperties(location, true, schema), new TestClock(at));
    }

    /**
     * Starts the schema guard as the application starts it, on {@code pool} and {@code clock}, with the schema files of
     * {@code dir} and without the UTC requirement of the server, and stops it again.
     */
    public static void startGuard(DataSource pool, Clock clock, Path dir) {
        String schema = TestSql.client(pool).sql("SELECT current_schema()").query(String.class).single();
        new SpringApplicationBuilder(LedgerSchemaGuardConfiguration.class).web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "logging.level.root=WARN",
                        "ledger.schema.location=" + dir.toUri(),
                        "ledger.schema.name=" + schema,
                        "ledger.schema.require-utc=false")
                .initializers(context -> {
                    context.getBeanFactory().registerSingleton("dataSource", pool);
                    context.getBeanFactory().registerSingleton("jdbcClient", JdbcClient.create(pool));
                    context.getBeanFactory().registerSingleton("jdbcTemplate", new JdbcTemplate(pool));
                    context.getBeanFactory().registerSingleton("clock", clock);
                    context.getBeanFactory().registerSingleton("jsonMapper", JsonMapper.builder().build());
                }).run().close();
    }
}
