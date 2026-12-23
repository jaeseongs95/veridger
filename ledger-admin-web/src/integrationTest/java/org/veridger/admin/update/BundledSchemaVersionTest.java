// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/** the installed schema version comes from the bundled schema files, wherever they are configured to be. */
@VeridgerKind("INT")
class BundledSchemaVersionTest {

    @EnableConfigurationProperties(SchemaProperties.class)
    static class WithSchemaSettings {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(BundledSchemaVersion.class);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7949")
    @Test
    @DisplayName("UPD-SCH-03: with no schema settings the version is the newest file of the default location")
    void defaultLocation() {
        var files = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        runner.run(context -> assertThat(context.getBean(BundledSchemaVersion.class).current())
                .isEqualTo(files.getLast().version()).isGreaterThanOrEqualTo(25));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7950")
    @Test
    @DisplayName("UPD-SCH-04: ledger.schema.location moves the files it reads; an empty location gives 0")
    void configuredLocation(@TempDir Path dir) throws Exception {
        Path empty = Files.createDirectory(dir.resolve("empty"));
        Path two = Files.createDirectory(dir.resolve("two"));
        Files.writeString(two.resolve("V1__first.sql"), "select 1;");
        Files.writeString(two.resolve("V2__second.sql"), "select 2;");
        runner.withUserConfiguration(WithSchemaSettings.class)
                .withPropertyValues("ledger.schema.location=" + two.toUri())
                .run(context -> assertThat(context.getBean(BundledSchemaVersion.class).current()).isEqualTo(2));
        runner.withUserConfiguration(WithSchemaSettings.class)
                .withPropertyValues("ledger.schema.location=" + empty.toUri())
                .run(context -> assertThat(context.getBean(BundledSchemaVersion.class).current()).isZero());
    }
}
