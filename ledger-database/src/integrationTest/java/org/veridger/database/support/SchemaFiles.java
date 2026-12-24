// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Directories of schema files for the tests of the schema migration and of the schema guard, and the guard started on
 * such a directory as the application starts it.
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

    /** A migrator of {@code schema} over the schema files at {@code location}, on a clock fixed at {@code at}. */
    public static SchemaMigrator migrator(DataSource dataSource, String schema, String location, Instant at) {
        return TestSchemaServices.migrator(dataSource, new SchemaProperties(location, true, schema), new TestClock(at));
    }

    /**
     * Starts the schema guard as the application starts it, on {@code pool} and {@code clock}, with the schema files of
     * {@code dir} and without the UTC requirement of the server.
     */
    public static ConfigurableApplicationContext startGuard(DataSource pool, Clock clock, Path dir) {
        String schema = JdbcClient.create(pool).sql("SELECT current_schema()").query(String.class).single();
        return new SpringApplicationBuilder(LedgerSchemaGuardConfiguration.class).web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "logging.level.root=WARN",
                        "ledger.schema.location=" + dir.toUri(),
                        "ledger.schema.name=" + schema,
                        "ledger.schema.require-utc=false")
                .initializers(context -> {
                    context.getBeanFactory().registerSingleton("dataSource", pool);
                    context.getBeanFactory().registerSingleton("jdbcClient", JdbcClient.create(pool));
                    context.getBeanFactory().registerSingleton("jdbcTemplate", new JdbcTemplate(pool));
                    context.getBeanFactory().registerSingleton("clock", clock);
                }).run();
    }

    /**
     * Upgrades {@code schema} from V54 to the latest version the way installations went: V55 and V56 each by itself (V56 is the
     * last file of 17.0.2, the release that {@code UpgradePath} upgrades from), then every later file. The files of the steps are
     * written below {@code dir}.
     */
    public static void upgradeFromV54(TestSchema schema, Path dir, Instant at) {
        for (int version : new int[] {55, 56}) {
            String files = shippedUpTo(dir.resolve("v" + version), version).toUri().toString();
            assertThat(migrator(schema.dataSource(), schema.name(), files, at).migrate()).containsExactly(version);
        }
        migrator(schema.dataSource(), schema.name(), SchemaProperties.DEFAULT_LOCATION, at).migrate();
    }
}
