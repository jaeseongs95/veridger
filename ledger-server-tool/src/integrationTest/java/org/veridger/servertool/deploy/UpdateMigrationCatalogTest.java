// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.RequiresOwnerOnlyStorage;
import org.veridger.database.schema.GrantApplier;
import org.veridger.servertool.support.PostgresDriverJar;

@VeridgerKind("INT")
@ExtendWith(OutputCaptureExtension.class)
class UpdateMigrationCatalogTest {
    private static final String TEMPLATE = GrantApplier.TEMPLATE;
    private static final String FIRST = "CREATE TABLE example (id BIGINT);";
    private static final String SECOND = "CREATE INDEX ix_example ON example (id);";
    private static final String GRANTS = "GRANT SELECT, INSERT ON example TO ${dml_account};";
    private static final String MORE_GRANTS = "GRANT SELECT, INSERT, DELETE ON example TO ${dml_account};";

    @TempDir
    Path directory;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9208")
    @Test
    void distinguishesJarOnlyUpdatesFromAnAppendedMigration() throws IOException {
        Path installed = installed();
        Path candidate = candidate(FIRST);
        assertThat(UpdateMigrationCatalog.requiresMigration(installed, candidate)).isFalse();
        candidate(FIRST, SECOND);
        assertThat(UpdateMigrationCatalog.requiresMigration(installed, candidate)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9209")
    @Test
    void refusesRewrittenMigrationsAndDifferentServiceCatalogs() throws IOException {
        Path installed = installed();
        Path candidate = candidate("DROP TABLE example;");
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("remove or rewrite");

        candidate(FIRST, SECOND);
        jar(candidate.resolve(DeployLayout.ADMIN_JAR), GRANTS, FIRST);
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("disagree");

        candidate(FIRST);
        jar(installed.resolve(DeployLayout.CLI_JAR), GRANTS, FIRST, SECOND);
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("remove or rewrite");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9210")
    @Test
    void refusesMissingMigrationLibrariesAndNonContiguousMigrations() throws IOException {
        Path installed = installed();
        Path archive = installed.resolve(DeployLayout.CLI_JAR);
        Path candidate = candidate(FIRST, SECOND);

        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            entry(zip, "META-INF/MANIFEST.MF", new byte[0]);
        }
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("Expected one ledger-database library");

        jar(archive, Map.of("db/README.md", "Not a migration"));
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("contiguous from V1");

        jar(archive, Map.of("db/V1__init.sql", FIRST, "db/V3__example.sql", SECOND));
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("contiguous from V1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9211")
    @Test
    void refusesDuplicateAndOversizedMigrations() throws IOException {
        Path installed = installed();
        Path archive = installed.resolve(DeployLayout.CLI_JAR);
        Path candidate = candidate(FIRST, SECOND);

        jar(archive, Map.of("db/V1__init.sql", FIRST, "db/V1__duplicate.sql", SECOND));
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("Oversized or duplicate migration");

        jar(archive, Map.of("db/V1__large.sql", " ".repeat(4 * 1024 * 1024 + 1)));
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("Oversized or duplicate migration");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9212")
    @Test
    @DisplayName("the same migration files with a changed grant template plan the database step, the same template does not")
    void aChangedGrantTemplateAloneRequiresTheDatabaseStep(CapturedOutput output) throws IOException {
        Path installed = installed();
        Path candidate = candidateWithGrants(MORE_GRANTS, FIRST);
        assertThat(UpdateMigrationCatalog.requiresMigration(installed, candidate)).isTrue();

        String[] plan = HostUpdateRun.line("plan", "lib", installed, "candidate", candidate, "etc", directory.resolve("settings"));
        assertThat(HostUpdateRun.run(plan)).isOne();
        assertThat(output.getOut()).doesNotContain("JARS_ONLY");
        assertThat(output.getErr()).contains("Automatic schema migration is not configured");

        candidate(FIRST);
        assertThat(UpdateMigrationCatalog.requiresMigration(installed, candidate)).isFalse();
        candidateWithGrants(MORE_GRANTS, FIRST, SECOND);
        assertThat(UpdateMigrationCatalog.requiresMigration(installed, candidate)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9213")
    @Test
    @DisplayName("an installed application without a grant template plans the database step; candidate JARs without one or disagreeing about it, and an oversized or doubled template, are refused")
    void theGrantTemplateOfTheCandidateIsRequiredAndAgreed() throws IOException {
        Path installed = installed();
        jar(installed.resolve(DeployLayout.CLI_JAR), Map.of("db/V1__example.sql", FIRST));
        Path candidate = candidate(FIRST);
        assertThat(UpdateMigrationCatalog.requiresMigration(installed, candidate)).isTrue();

        jar(installed.resolve(DeployLayout.CLI_JAR), GRANTS, FIRST);
        jar(candidate.resolve(DeployLayout.MCP_JAR), MORE_GRANTS, FIRST);
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("disagree");

        for (String name : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            jar(candidate.resolve(name), Map.of("db/V1__example.sql", FIRST));
        }
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("no grant template");

        jar(installed.resolve(DeployLayout.CLI_JAR), Map.of("db/V1__example.sql", FIRST,
                TEMPLATE, " ".repeat(4 * 1024 * 1024 + 1)));
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("Oversized or duplicate migration " + TEMPLATE);

        // ZipOutputStream refuses a second entry of one name, so the second template gets its name after the archive is written
        String other = TEMPLATE.substring(0, TEMPLATE.length() - 1) + "X";
        var library = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(library)) {
            entry(zip, "db/V1__example.sql", FIRST.getBytes(StandardCharsets.UTF_8));
            entry(zip, TEMPLATE, GRANTS.getBytes(StandardCharsets.UTF_8));
            entry(zip, other, MORE_GRANTS.getBytes(StandardCharsets.UTF_8));
        }
        String bytes = library.toString(StandardCharsets.ISO_8859_1).replace(other, TEMPLATE);
        try (var zip = new ZipOutputStream(Files.newOutputStream(installed.resolve(DeployLayout.CLI_JAR)))) {
            entry(zip, "BOOT-INF/lib/ledger-database-5.0.0.jar", bytes.getBytes(StandardCharsets.ISO_8859_1));
        }
        assertThatThrownBy(() -> UpdateMigrationCatalog.requiresMigration(installed, candidate))
                .isInstanceOf(IOException.class).hasMessageContaining("Oversized or duplicate migration " + TEMPLATE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9214")
    @Test
    void plansJarOnlyUpdatesWithoutCredentialsAndRequiresProvisioningForSchemaChanges(CapturedOutput output)
            throws IOException {
        Path installed = installed();
        Path candidate = candidate(FIRST);
        Path settings = directory.resolve("settings");
        String[] args = HostUpdateRun.line("plan", "lib", installed, "candidate", candidate, "etc", settings);

        assertThat(HostUpdateRun.run(args)).isZero();
        assertThat(output.getOut()).contains("JARS_ONLY");
        candidate(FIRST, SECOND);
        assertThat(HostUpdateRun.run(args)).isOne();
        assertThat(output.getErr()).contains("Automatic schema migration is not configured");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9215")
    @Test
    @RequiresOwnerOnlyStorage
    void plansMigrationOnlyForTheProvisionedDatabase(CapturedOutput output) throws IOException {
        Path installed = installed();
        Path candidate = candidate(FIRST, SECOND);
        Path settings = Files.createDirectory(directory.resolve("settings"));
        String url = "jdbc:postgresql://localhost/test";
        String app = "app_account";
        Files.writeString(settings.resolve("application.yaml"),
                "ledger.jdbc.url: " + url + "\nledger.jdbc.username: " + app + "\n");
        String executable = ProcessHandle.current().info().command().orElseThrow();
        byte[] credential = (UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);
        String[] provision = HostUpdateRun.with(HostUpdateRun.line("provision", "lib", installed, "etc", settings,
                "driver-jar", PostgresDriverJar.path(), "pg-dump", executable, "owner-account", "owner_account",
                "jdbc-url", url, "app-account", app), "--stdin");
        assertThat(HostUpdateRun.run(() -> new ByteArrayInputStream(credential), provision)).isZero();
        Files.createFile(installed.resolve(".schema-updates"));
        String[] plan = HostUpdateRun.line("plan", "lib", installed, "candidate", candidate, "etc", settings);

        assertThat(HostUpdateRun.run(plan)).isZero();
        assertThat(output.getOut()).contains("MIGRATE");

        Files.writeString(settings.resolve("local.yaml"), "ledger.schema.name: other_schema\n");
        assertThat(HostUpdateRun.run(plan)).isOne();
        assertThat(output.getErr()).contains("Database settings changed");
    }

    private Path installed() throws IOException {
        Path path = Files.createDirectory(directory.resolve("installed"));
        jar(path.resolve(DeployLayout.CLI_JAR), GRANTS, FIRST);
        return path;
    }

    /** A candidate whose three JARs ship the grant template {@link #GRANTS} and the migration files. */
    private Path candidate(String... migrations) throws IOException {
        return candidateWithGrants(GRANTS, migrations);
    }

    private Path candidateWithGrants(String grants, String... migrations) throws IOException {
        Path path = Files.createDirectories(directory.resolve("candidate"));
        for (String name : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            jar(path.resolve(name), grants, migrations);
        }
        return path;
    }

    private static void jar(Path target, String grants, String... migrations) throws IOException {
        var contents = new LinkedHashMap<String, String>();
        contents.put(TEMPLATE, grants);
        for (int i = 0; i < migrations.length; i++) {
            contents.put("db/V" + (i + 1) + "__example.sql", migrations[i]);
        }
        jar(target, contents);
    }

    private static void jar(Path target, Map<String, String> contents) throws IOException {
        var library = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(library)) {
            for (var file : contents.entrySet()) {
                entry(zip, file.getKey(), file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        try (var zip = new ZipOutputStream(Files.newOutputStream(target))) {
            entry(zip, "BOOT-INF/lib/ledger-database-5.0.0.jar", library.toByteArray());
        }
    }

    private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }
}
