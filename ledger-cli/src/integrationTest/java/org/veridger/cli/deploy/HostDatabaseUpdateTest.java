// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ExitStatus;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.PostgresDriverJar;
import org.veridger.cli.support.RequiresOwnerOnlyStorage;
import org.veridger.cli.support.RequiresPosixPermissions;
import org.veridger.cli.support.SwappedFile;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.NewFile;
import org.veridger.files.PosixAccess;
import org.veridger.files.WellKnownAccount;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

@VeridgerKind("INT")
@ExtendWith(OutputCaptureExtension.class)
@RequiresOwnerOnlyStorage
class HostDatabaseUpdateTest {
    private static final String URL = "jdbc:postgresql://127.0.0.1/ledger";
    private static final String APP = "ledger_app";
    private static final String OWNER = "ledger_owner";
    private static final String SERVICE_ACCOUNT = "NT AUTHORITY\\LocalService";
    private static final int LAST_VERSION_OF_17_0_2 = 56;
    private static final String MARKER = ".schema-updates";
    private static final String SETTINGS = "application.yaml";
    private static final String LOCAL = "local.yaml";

    @TempDir
    Path temp;
    private Path installed;
    private Path settings;
    private Path privateDirectory;

    @BeforeEach
    void directories() throws IOException {
        installed = Files.createDirectory(temp.resolve("installed"));
        settings = Files.createDirectory(temp.resolve("settings"));
        privateDirectory = installed.resolve("schema-update");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9153")
    @Test
    void validatesTheEffectiveSettingsBeforeStoringOwnerCredentials(CapturedOutput output) throws IOException {
        Path dump = dumpProgram("exit 0", "exit /b 0");
        writeSettings(settings.resolve(SETTINGS), URL, APP, SchemaProperties.DEFAULT_NAME);
        Files.writeString(settings.resolve(LOCAL), "ledger.jdbc.username: overridden_app\n");
        String secret = UUID.randomUUID().toString();

        assertThat(provision(dump, OWNER, URL, APP, secret)).isOne();
        assertThat(output.getErr()).contains("differ from the effective database settings");
        assertThat(HostUpdateRun.run(provisionLine(dump, OWNER, "jdbc:postgresql://127.0.0.1/other", "overridden_app")))
                .isOne();
        assertThat(HostUpdateRun.run(InputStream::nullInputStream,
                HostUpdateRun.with(provisionLine(dump, OWNER, URL, "overridden_app"), "--stdin"))).isOne();
        assertThat(provision(dump, OWNER, URL, "overridden_app", "")).isOne();
        assertThat(output.getErr()).contains("owner password is required");
        assertThat(provision(dump, "OVERRIDDEN_APP", URL, "overridden_app", secret)).isOne();
        assertThat(provision(dump, "bad owner name", URL, "overridden_app", secret)).isOne();
        assertThat(output.getErr()).contains("separate PostgreSQL database owner");
        assertThat(provision(Path.of("pg_dump"), OWNER, URL, "overridden_app", secret)).isOne();
        assertThat(output.getErr()).contains("absolute path");
        assertThat(privateDirectory).doesNotExist();

        Files.createFile(installed.resolve(MARKER));
        assertThat(provision(dump, OWNER, URL, "overridden_app", secret)).isZero();
        assertThat(installed.resolve(MARKER)).doesNotExist();
        assertThat(privateDirectory.resolve("postgresql.jar")).hasSameBinaryContentAs(PostgresDriverJar.path());
        assertThat(privateDirectory.resolve("settings.properties")).content()
                .contains("appAccount=overridden_app", "owner=" + OWNER, "driverHash=").doesNotContain(secret);
        assertThat(Files.readString(privateDirectory.resolve("owner-password")).equals(secret + "\n")).isTrue();
        assertThat(output.getAll().contains(secret)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9154")
    @ParameterizedTest
    @ValueSource(strings = {"jdbc:h2:mem:test", "jdbc:postgresql://bad host/db", "jdbc:postgresql:///db",
        "jdbc:postgresql://user@localhost/db", "jdbc:postgresql://a,b/db", "jdbc:postgresql://localhost/db#fragment",
        "jdbc:postgresql://localhost/", "jdbc:postgresql://localhost:0/db", "jdbc:postgresql://localhost:65536/db",
        "jdbc:postgresql://localhost/db?unrecognized=invalid"})
    void refusesEndpointsThatCannotBeBackedUpSafely(String url, CapturedOutput output) throws IOException {
        writeSettings(settings.resolve(SETTINGS), url, APP, SchemaProperties.DEFAULT_NAME);
        assertThat(provision(temp.resolve("unneeded"), OWNER, url, APP, "")).isOne();
        assertThat(output.getErr()).contains("single-host PostgreSQL JDBC URL");
        assertThat(privateDirectory).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9155")
    @Test
    void refusesUnsafeSettingsFilesAndInvalidDatabaseIdentifiers(CapturedOutput output) throws IOException {
        Path file = settings.resolve(SETTINGS);
        Path dump = temp.resolve("unneeded");
        assertThat(provision(dump, OWNER, URL, APP, "")).isOne();
        assertThat(output.getErr()).contains("single-host PostgreSQL JDBC URL");

        Files.createDirectory(file);
        assertThat(provision(dump, OWNER, URL, APP, "")).isOne();
        assertThat(output.getErr()).contains("unsafe database settings file");

        Files.delete(file);
        Files.writeString(file, " ".repeat(1024 * 1024 + 1));
        assertThat(provision(dump, OWNER, URL, APP, "")).isOne();
        assertThat(output.getErr()).contains("unsafe database settings file");

        Files.writeString(file, "ledger.jdbc.username: ledger_app\n---\nledger.jdbc.username: other_app\n");
        assertThat(provision(dump, OWNER, URL, APP, "")).isOne();
        assertThat(output.getErr())
                .contains("Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in application.yaml")
                .contains("one document per YAML settings file");

        writeSettings(file, URL, "not an account", SchemaProperties.DEFAULT_NAME);
        assertThat(provision(dump, OWNER, URL, "not an account", "")).isOne();
        assertThat(output.getErr()).contains("Invalid database application account or schema");

        writeSettings(file, URL, APP, "Invalid-Schema");
        assertThat(provision(dump, OWNER, URL, APP, "")).isOne();
        assertThat(output.getErr()).contains("Invalid database application account or schema");
        assertThat(privateDirectory).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9156")
    @Test
    @RequiresPosixPermissions
    void refusesToStoreSecretsInALinkOrAnAccessibleDirectory(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve(SETTINGS), URL, APP, SchemaProperties.DEFAULT_NAME);
        Path dump = dumpProgram("exit 0", "exit /b 0");
        Path other = Files.createDirectory(temp.resolve("other"));
        Files.createSymbolicLink(privateDirectory, other);
        String secret = UUID.randomUUID().toString();

        assertThat(provision(dump, OWNER, URL, APP, secret)).isOne();
        assertThat(output.getErr()).contains("Refused a link");
        assertThat(other).isEmptyDirectory();

        Files.delete(privateDirectory);
        Files.createDirectory(privateDirectory, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwxr-xr-x")));
        assertThat(provision(dump, OWNER, URL, APP, secret)).isOne();
        assertThat(output.getErr()).contains("mode 0700");
        assertThat(privateDirectory).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9157")
    @Test
    @DisplayName("the owner password, the settings and the pinned driver are stored where no other account reaches them, and no temporary file of the replacement stays (the permissions are those of ledger-files)")
    void storesTheOwnerPasswordWhereNoOtherAccountReachesIt() throws IOException {
        writeSettings(settings.resolve(SETTINGS), URL, APP, SchemaProperties.DEFAULT_NAME);
        Path dump = dumpProgram("exit 0", "exit /b 0");

        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        // a second run replaces the files through temporary files and leaves the same protection
        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();

        assertThat(BroadAccess.supported(privateDirectory)).isTrue();
        for (String name : new String[] {"", "owner-password", "settings.properties", "postgresql.jar"}) {
            Path path = privateDirectory.resolve(name);
            assertReachedByTheInstallerAccountsOnly(path);
        }
        assertNoTemporaryPassfiles();
    }

    /**
     * No account but the ones the update folder is made for reaches the path: where there are POSIX permissions no group or other
     * bit; where there are ACLs every ALLOW entry is one of SYSTEM, the Administrators and the account of this process, whoever
     * owns the path (a process with the administrator token makes what it creates owned by the group Administrators, so the owner
     * is no reference: the owner password must still be open to the account of the installer and to nobody else).
     */
    private void assertReachedByTheInstallerAccountsOnly(Path path) throws IOException {
        if (FileKind.of(path) != FileKind.ACL) {
            assertThat(BroadAccess.reachedByOthers(path)).as(path.toString()).isFalse();
            return;
        }
        var accounts = new SystemHostAccounts();
        Set<UserPrincipal> allowed = Set.of(accounts.wellKnown(path.getFileSystem(), WellKnownAccount.SYSTEM),
                accounts.wellKnown(path.getFileSystem(), WellKnownAccount.ADMINISTRATORS),
                new SystemProcessUser().current(path.getFileSystem()));
        assertThat(AclAccess.read(path)).as(path.toString()).isNotEmpty().allSatisfy(entry -> {
            if (entry.type() == AclEntryType.ALLOW) {
                assertThat(allowed).as(path + " allows " + entry.principal().getName()).contains(entry.principal());
            }
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9158")
    @Test
    void writesTheBackupUsingAnEscapedTemporaryPassfile(CapturedOutput output) throws IOException {
        String url = "jdbc:postgresql://[::1]:5440/ledger?sslmode=require";
        writeSettings(settings.resolve(SETTINGS), url, APP, SchemaProperties.DEFAULT_NAME);
        Path dump = dumpProgram("""
                printf '%s\\n' "$*" "$PGSSLMODE" "$PGCONNECT_TIMEOUT"
                cat "$PGPASSFILE"
                printf 'custom archive fixture' > "${3#--file=}"
                """, """
                @echo %*
                @echo %PGSSLMODE%
                @echo %PGCONNECT_TIMEOUT%
                @type "%PGPASSFILE%"
                @echo custom archive fixture>"%~dp0backups\\database.dump"
                @exit /b 0
                """);
        String secret = "fixture:" + UUID.randomUUID() + "\\end";
        assertThat(provision(dump, OWNER, url, APP, secret)).isZero();
        Files.createFile(installed.resolve(MARKER));
        Path backup = temp.resolve("backups");

        assertThat(backup(backup)).isZero();
        assertThat(backup.resolve("database.dump")).content().contains("custom archive fixture");
        var invocation = Files.readAllLines(backup.resolve("backup.log"));
        assertThat(invocation.getFirst()).contains("--no-password", "--format=custom",
                "--file=" + backup.resolve("database.dump"), "--host=::1", "--port=5440",
                "--username=" + OWNER, "--dbname=ledger");
        assertThat(invocation.subList(1, invocation.size())).containsExactly("require", "10",
                "\\:\\:1:5440:ledger:" + OWNER + ":" + secret.replace("\\", "\\\\").replace(":", "\\:"));
        assertThat(output.getAll().contains(secret)).isFalse();
        assertNoTemporaryPassfiles();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9159")
    @Test
    void removesThePassfileWhenBackupFailsOrProducesAnEmptyArchive(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve(SETTINGS), URL, APP, SchemaProperties.DEFAULT_NAME);
        Path dump = dumpProgram("exit 4", "exit /b 4");
        String secret = UUID.randomUUID().toString();
        assertThat(provision(dump, OWNER, URL, APP, secret)).isZero();
        Files.createFile(installed.resolve(MARKER));
        Path failed = temp.resolve("failed");
        assertThat(backup(failed)).isOne();
        assertThat(output.getErr()).contains("PostgreSQL backup failed");
        assertThat(failed.resolve("database.dump")).doesNotExist();
        assertNoTemporaryPassfiles();

        dumpProgram(": > \"${3#--file=}\"", "@type nul > \"%~dp0empty\\database.dump\"\n@exit /b 0");
        Path empty = temp.resolve("empty");
        assertThat(backup(empty)).isOne();
        assertThat(output.getErr()).contains("PostgreSQL backup is empty");
        assertNoTemporaryPassfiles();

        Files.delete(privateDirectory.resolve("owner-password"));
        assertThat(backup(temp.resolve("missing-secret"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");
        assertThat(output.getAll().contains(secret)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9716")
    @Test
    void startsTheCandidateToMigrateFrom1702ToLatestAndPropagatesChildFailure(CapturedOutput output)
            throws IOException {
        var database = TestDatabase.shared();
        var db = database.settings();
        var ownerPassword = db.ownerPassword();
        if (ownerPassword.isEmpty() && System.getenv("CI") != null && !System.getenv("CI").isBlank()) {
            org.assertj.core.api.Assertions.fail("CI must configure ledger.test.jdbc-password-file so candidate V56 migration is never skipped");
        }
        assumeTrue(ownerPassword.isPresent(), "The candidate migration reads a test database password from stdin");
        String secret = ownerPassword.orElseThrow();
        try (var schema = database.newSchema()) {
            var jdbc = JdbcClient.create(schema.dataSource());
            schema.allowUsage(db.appUser());
            installBaselineSchema(schema, jdbc);
            writeSettings(settings.resolve(SETTINGS), db.url(), db.appUser(), schema.name());
            Path dump = dumpProgram("exit 0", "exit /b 0");
            assertThat(provision(dump, db.user(), db.url(), db.appUser(), secret)).isZero();
            Files.createFile(installed.resolve(MARKER));
            Path candidate = Files.createDirectory(temp.resolve("candidate"));
            Path backup = Files.createDirectory(temp.resolve("backup"));

            assertThat(migrate(candidate, backup)).isOne();
            assertThat(output.getErr()).contains("Database migration failed");
            assertThat(backup.resolve("migration.log")).content().contains("Unable to access jarfile");

            Path jar = Path.of(Objects.requireNonNull(System.getProperty("ledger.test.cli-jar")));
            Files.copy(jar, candidate.resolve(DeployLayout.CLI_JAR));
            // CMP-17: the candidate refuses a database that skipped the last release of the previous major version (here
            // the one at V55) before it changes anything, and the updater reports the failure of the child
            List<@Nullable String> historyBefore = jdbc.sql("SELECT version || '/' || outcome FROM schema_history ORDER BY version, attempt")
                    .query(String.class).list();
            assertThat(migrate(candidate, backup)).isOne();
            assertThat(backup.resolve("migration.log")).content().contains("V55").contains("17.0.2");
            assertThat(jdbc.sql("SELECT version || '/' || outcome FROM schema_history ORDER BY version, attempt")
                    .query(String.class).list()).isEqualTo(historyBefore);

            // the step through 17.0.2 (its files up to V56), then the candidate of this major version
            stepThroughRelease1702(schema);
            int result = migrate(candidate, backup);
            assertThat(result).as("candidate migration exit code (see the migration log)").isZero();
            assertThat(jdbc.sql("SELECT version || '/' || outcome FROM schema_history ORDER BY version, attempt")
                    .query(String.class).list()).containsExactlyElementsOf(shippedVersions().stream()
                            .map(version -> version + "/SUCCEEDED").toList());
            assertSchemaOfTheNewestVersion(schema, jdbc);
            assertThat(jdbc.sql("SELECT character_maximum_length FROM information_schema.columns "
                    + "WHERE table_schema = :schema AND table_name = 'oauth_pending_consent' AND column_name = 'client_state'")
                    .param("schema", schema.name()).query(Integer.class).single()).isEqualTo(4096);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM pg_indexes "
                    + "WHERE schemaname = :schema AND indexname IN ('ix_trun_proj_ms_pub', 'ix_trun_proj_ms_pub_nonci')")
                    .param("schema", schema.name()).query(Long.class).single()).isEqualTo(2L);
            assertThat(jdbc.sql("SELECT id, project_id, name, status FROM milestone")
                    .query().singleRow()).containsEntry("id", "version-1").containsEntry("project_id", "legacy")
                    .containsEntry("name", "1.0.0").containsEntry("status", "ACTIVE");
            assertThat(jdbc.sql("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item")
                    .query().singleRow()).containsEntry("project_id", "legacy").containsEntry("milestone_id", "version-1")
                    .containsEntry("item_kind", "issue").containsEntry("item_id", "LEGACY-I-0001");
            assertThat(output.getAll().contains(secret)).isFalse();
        }
    }

    private static List<Integer> shippedVersions() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION).stream()
                .map(MigrationFile::version).toList();
    }

    /** What the files of 17.0.2 (V56) and of this major version leave: their tables, columns, constraints and codes. */
    private static void assertSchemaOfTheNewestVersion(TestSchema schema, JdbcClient jdbc) {
        assertThat(jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = :schema")
                .param("schema", schema.name()).query(String.class).list())
                .contains("test_case_seq", "test_case_milestone", "test_case_test", "test_case_spec", "test_result_part",
                        "history_milestone", "test_tag", "test_case_tag")
                .doesNotContain("test_plan_head", "test_plan_rev", "test_plan_member", "test_plan_diff", "test_plan_decision");
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'TEST_CASE_KIND' ORDER BY sort_order")
                .query(String.class).list()).containsExactlyInAnyOrder("UNIT", "INT", "E2E", "SEC", "UI", "CLI", "MIG", "MANUAL");
        assertThat(jdbc.sql("SELECT column_name FROM information_schema.columns "
                + "WHERE table_schema = :schema AND table_name = 'test_case'").param("schema", schema.name())
                .query(String.class).list()).contains("inputs", "postconditions", "environment").doesNotContain("case_tags");
        assertThat(jdbc.sql("SELECT conname FROM pg_constraint WHERE contype = 'c' AND connamespace = "
                + "(SELECT oid FROM pg_namespace WHERE nspname = :schema)").param("schema", schema.name())
                .query(String.class).list()).as("constraints of a condition").isEmpty();
    }

    /** Migrates the schema with the shipped files up to the last one of release 17.0.2, as that release did. */
    private void stepThroughRelease1702(TestSchema schema) throws IOException {
        Path migrations = Files.createDirectory(temp.resolve("step-" + LAST_VERSION_OF_17_0_2));
        for (var source : MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)) {
            if (source.version() <= LAST_VERSION_OF_17_0_2) {
                Files.writeString(migrations.resolve(source.fileName()), source.text());
            }
        }
        TestSchemaServices.migrator(schema.dataSource(), new SchemaProperties(migrations.toUri().toString(), true, schema.name()),
                Clock.systemUTC()).migrate();
    }

    private void installBaselineSchema(TestSchema schema, JdbcClient jdbc) throws IOException {
        Path migrations = Files.createDirectory(temp.resolve("baseline"));
        var sources = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        for (var source : sources) {
            if (source.version() <= LAST_VERSION_OF_17_0_2 - 1) {
                Files.writeString(migrations.resolve(source.fileName()), source.text());
            }
        }
        TestSchemaServices.migrator(schema.dataSource(), new SchemaProperties(migrations.toUri().toString(), true, schema.name()),
                Clock.systemUTC()).migrate();
        jdbc.sql("INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by) "
                + "VALUES ('legacy', 'LEGACY', 'Legacy', 1, 0, 0, 1, 'user:owner')").update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                + "VALUES ('version-1', 'legacy', '1.0.0', NULL, 'ACTIVE', 1)")
                .update();
        jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                + "VALUES ('legacy', 'version-1', 'issue', 'LEGACY-I-0001')").update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9160")
    @Test
    void initAttachmentKeyCreatesKeyAndLocalYamlOnceAndPreservesExistingSettings() throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("attachments"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        writeAttachmentSettings(settings.resolve(SETTINGS), attDir, keyDir);
        HostAccounts accounts = serviceAccountsMatching(settings);

        assertThat(initKey(accounts, settings)).isZero();
        List<Path> createdKeys;
        try (var stream = Files.list(keyDir)) {
            createdKeys = stream.toList();
        }
        assertThat(createdKeys).hasSize(1);
        String keyId = createdKeys.getFirst().getFileName().toString();
        assertThat(keyId).matches("key-[0-9a-f]{16}");
        byte[] keyBytes = Files.readAllBytes(createdKeys.getFirst());
        assertThat(keyBytes).hasSize(32);
        String firstLocal = Files.readString(settings.resolve(LOCAL));
        assertThat(firstLocal).contains("ledger.attachments.active-key-id: '" + keyId + "'");
        var parsed = new YamlPropertySourceLoader().load("local", new FileSystemResource(settings.resolve(LOCAL)));
        assertThat(parsed.getFirst().getProperty("ledger.attachments.active-key-id")).isEqualTo(keyId);
        if (FileKind.of(settings) == FileKind.POSIX) {
            assertThat(PosixFilePermissions.toString(PosixAccess.read(createdKeys.getFirst()).mode()))
                    .isEqualTo("rw-------");
            assertThat(PosixFilePermissions.toString(PosixAccess.read(settings.resolve(LOCAL)).mode()))
                    .isEqualTo("rw-r-----");
        }

        // Second run is idempotent: keeps the same key and local.yaml untouched (also via default CLI run)
        assertThat(initKey(settings, SERVICE_ACCOUNT)).isZero();
        try (var stream = Files.list(keyDir)) {
            assertThat(stream.map(p -> p.getFileName().toString()).toList()).containsExactly(keyId);
        }
        assertThat(Files.readAllBytes(createdKeys.getFirst())).isEqualTo(keyBytes);
        assertThat(Files.readString(settings.resolve(LOCAL))).isEqualTo(firstLocal);

        // Existing local.yaml without trailing newline preserves prior settings when appending active-key-id in a new document
        Path secondEtc = Files.createDirectory(temp.resolve("settings-append"));
        Path secondKeyDir = Files.createDirectory(secondEtc.resolve("attachment-keys"));
        writeAttachmentSettings(secondEtc.resolve(SETTINGS), attDir, secondKeyDir);
        String existingOwner = "ledger:\n  admin:\n    sign-in: token";
        Files.writeString(secondEtc.resolve(LOCAL), existingOwner);
        assertThat(initKey(accounts, secondEtc)).isZero();
        String merged = Files.readString(secondEtc.resolve(LOCAL));
        assertThat(merged).startsWith(existingOwner + "\n---\n# Added by setup:");
        var mergedYaml = new YamlPropertySourceLoader().load("local", new FileSystemResource(secondEtc.resolve(LOCAL)));
        assertThat(mergedYaml).hasSize(2);
        assertThat(mergedYaml.getFirst().getProperty("ledger.admin.sign-in")).isEqualTo("token");
        assertThat(mergedYaml.getLast().getProperty("ledger.attachments.active-key-id")).asString()
                .matches("key-[0-9a-f]{16}");

        // Existing empty local.yaml appends without leading separator; non-blank local.yaml always starts a new YAML document
        Path emptyLocalEtc = Files.createDirectory(temp.resolve("settings-empty-local"));
        Path emptyLocalKeys = Files.createDirectory(emptyLocalEtc.resolve("attachment-keys"));
        writeAttachmentSettings(emptyLocalEtc.resolve(SETTINGS), attDir, emptyLocalKeys);
        Files.writeString(emptyLocalEtc.resolve(LOCAL), "");
        assertThat(initKey(accounts, emptyLocalEtc)).isZero();
        assertThat(Files.readString(emptyLocalEtc.resolve(LOCAL))).startsWith("# Added by setup:");

        Path trailingNewlineEtc = Files.createDirectory(temp.resolve("settings-trailing-nl"));
        Path trailingNewlineKeys = Files.createDirectory(trailingNewlineEtc.resolve("attachment-keys"));
        writeAttachmentSettings(trailingNewlineEtc.resolve(SETTINGS), attDir, trailingNewlineKeys);
        Files.writeString(trailingNewlineEtc.resolve(LOCAL), "ledger.attachments.active-key-id: '   '\n");
        assertThat(initKey(accounts, trailingNewlineEtc)).isZero();
        String afterBlankKey = Files.readString(trailingNewlineEtc.resolve(LOCAL));
        assertThat(afterBlankKey).startsWith("ledger.attachments.active-key-id: '   '\n---\n# Added by setup:");
        var parsedBlankKey = new YamlPropertySourceLoader().load("local",
                new FileSystemResource(trailingNewlineEtc.resolve(LOCAL)));
        assertThat(parsedBlankKey).hasSize(2);
        assertThat(parsedBlankKey.getLast().getProperty("ledger.attachments.active-key-id")).asString()
                .matches("key-[0-9a-f]{16}");
        assertThat(initKey(accounts, trailingNewlineEtc)).isZero();
        assertThat(Files.readString(trailingNewlineEtc.resolve(LOCAL))).isEqualTo(afterBlankKey);

        // Nested active-key-id already present in local.yaml does not create another key
        Path nestedEtc = Files.createDirectory(temp.resolve("settings-nested"));
        Path nestedKeyDir = Files.createDirectory(nestedEtc.resolve("attachment-keys"));
        writeAttachmentSettings(nestedEtc.resolve(SETTINGS), attDir, nestedKeyDir);
        String nestedYaml = "ledger:\n  attachments:\n    active-key-id: key-0123456789abcdef\n";
        Files.writeString(nestedEtc.resolve(LOCAL), nestedYaml);
        assertThat(initKey(nestedEtc, SERVICE_ACCOUNT)).isZero();
        try (var stream = Files.list(nestedKeyDir)) {
            assertThat(stream.toList()).isEmpty();
        }
        assertThat(Files.readString(nestedEtc.resolve(LOCAL))).isEqualTo(nestedYaml);

        // No attachment settings or blank/partial attachment settings: no-op
        Path noAttEtc = Files.createDirectory(temp.resolve("settings-no-att"));
        writeSettings(noAttEtc.resolve(SETTINGS), URL, APP, SchemaProperties.DEFAULT_NAME);
        assertThat(initKey(noAttEtc, SERVICE_ACCOUNT)).isZero();
        assertThat(noAttEtc.resolve(LOCAL)).doesNotExist();

        Path blankDirEtc = Files.createDirectory(temp.resolve("settings-blank-dir"));
        Files.writeString(blankDirEtc.resolve(SETTINGS), "ledger.attachments.directory: '  '\n");
        assertThat(initKey(blankDirEtc, SERVICE_ACCOUNT)).isZero();
        assertThat(blankDirEtc.resolve(LOCAL)).doesNotExist();

        Path missingKeyDirSettingEtc = Files.createDirectory(temp.resolve("settings-missing-keydir"));
        Files.writeString(missingKeyDirSettingEtc.resolve(SETTINGS),
                "ledger.attachments.directory: '" + attDir.toString().replace('\\', '/') + "'\n");
        assertThat(initKey(missingKeyDirSettingEtc, SERVICE_ACCOUNT)).isZero();
        assertThat(missingKeyDirSettingEtc.resolve(LOCAL)).doesNotExist();

        Path blankKeyDirSettingEtc = Files.createDirectory(temp.resolve("settings-blank-keydir"));
        Files.writeString(blankKeyDirSettingEtc.resolve(SETTINGS),
                "ledger.attachments.directory: '" + attDir.toString().replace('\\', '/') + "'\n"
                        + "ledger.attachments.key-directory: '   '\n");
        assertThat(initKey(blankKeyDirSettingEtc, SERVICE_ACCOUNT)).isZero();
        assertThat(blankKeyDirSettingEtc.resolve(LOCAL)).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9161")
    @Test
    @RequiresPosixPermissions
    void initAttachmentKeyRefusesUnknownPosixServiceAccountViaDefaultHostLookup(CapturedOutput output) throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("unknown-svc-att"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        writeAttachmentSettings(settings.resolve(SETTINGS), attDir, keyDir);

        assertThat(initKey(settings, "veridger-nonexistent-test-account")).isOne();
        assertThat(output.getErr()).contains("host-update:");
        try (var stream = Files.list(keyDir)) {
            assertThat(stream.toList()).isEmpty();
        }
        assertThat(settings.resolve(LOCAL)).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9717")
    @Test
    void initAttachmentKeyRefusesBlankServiceAccountAndExistingKeyCollision() throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("collision-attachments"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        writeAttachmentSettings(settings.resolve(SETTINGS), attDir, keyDir);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> HostDatabaseUpdate.initAttachmentKey(settings, " ", false, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Service account");

        Path existingKey = keyDir.resolve("key-0123456789abcdef");
        byte[] sentinel = new byte[] {1, 2, 3, 4};
        Files.write(existingKey, sentinel);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> HostDatabaseUpdate.initAttachmentKey(settings, SERVICE_ACCOUNT, false, null, null,
                        () -> "key-0123456789abcdef"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("already exists");
        assertThat(Files.readAllBytes(existingKey)).isEqualTo(sentinel);
        assertThat(settings.resolve(LOCAL)).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9162")
    @Test
    void initAttachmentKeyAppliesServiceOnlyModeToKeyAndRootGroupReadModeToLocalYaml() throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("posix-attachments"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        writeAttachmentSettings(settings.resolve(SETTINGS), attDir, keyDir);
        UserPrincipal svcUser = () -> "veridger";
        GroupPrincipal svcGroup = () -> "veridger";
        HostAccounts accounts = new HostAccounts() {
            @Override
            public UserPrincipal user(FileSystem fs, String name) {
                assertThat(name).isEqualTo("veridger");
                return svcUser;
            }

            @Override
            public UserPrincipal wellKnown(FileSystem fs, WellKnownAccount account) {
                throw new UnsupportedOperationException();
            }

            @Override
            public GroupPrincipal group(FileSystem fs, String name) {
                assertThat(name).isEqualTo("veridger");
                return svcGroup;
            }
        };
        record Applied(Path parent, String mode, @Nullable UserPrincipal owner, @Nullable GroupPrincipal group) {}
        List<Applied> calls = new ArrayList<>();

        String keyId = HostDatabaseUpdate.initAttachmentKey(settings, "veridger", true, accounts,
                (folder, name, file, content) -> {
                    calls.add(new Applied(folder, file.permissions(), file.owner(), file.group()));
                    HostDatabaseUpdate.writePinned(folder, name, NewFile.ownerOnly(folder), content);
                });

        assertThat(keyId).matches("key-[0-9a-f]{16}");
        assertThat(calls).containsExactly(
                new Applied(keyDir, "rw-------", svcUser, svcGroup),
                new Applied(settings, "rw-r-----", null, svcGroup));
        assertThat(keyDir.resolve(Objects.requireNonNull(keyId))).isRegularFile().hasSize(32);
        assertThat(settings.resolve(LOCAL)).content().contains("'" + keyId + "'");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9718")
    @Test
    @DisplayName("another file that takes the path of the new local.yaml before it gets the name never becomes the settings")
    void initAttachmentKeyNeverTakesASwappedLocalYaml() throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("swapped-attachments"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        writeAttachmentSettings(settings.resolve(SETTINGS), attDir, keyDir);

        SwappedFile.assertNeverInstalled(settings,
                etc -> HostDatabaseUpdate.initAttachmentKey(etc, SERVICE_ACCOUNT, false, null, null),
                () -> assertThat(settings.resolve(LOCAL)).content().contains("ledger.attachments.active-key-id: 'key-"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9163")
    @Test
    void initAttachmentKeyRefusesInvalidArgumentsUnsafePathsAndKeyDirInsideAttachments(CapturedOutput output)
            throws IOException {
        assertThat(HostUpdateRun.run(HostUpdateRun.line("init-attachment-key", "etc", settings)))
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(HostUpdateRun.run(HostUpdateRun.line("init-attachment-key", "etc", settings, "service-account", "   ")))
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(initKey(temp.resolve("missing-etc"), SERVICE_ACCOUNT)).isOne();

        Path attDir = Files.createDirectory(temp.resolve("att-root"));
        Path insideKeyDir = Files.createDirectory(attDir.resolve("keys-inside"));
        writeAttachmentSettings(settings.resolve(SETTINGS), attDir, insideKeyDir);
        assertThat(initKey(settings, SERVICE_ACCOUNT)).isOne();
        assertThat(output.getErr()).contains("must not be inside the attachment directory");

        // Missing key directory is refused
        Path missingKeyEtc = Files.createDirectory(temp.resolve("missing-key-etc"));
        writeAttachmentSettings(missingKeyEtc.resolve(SETTINGS), attDir, missingKeyEtc.resolve("attachment-keys"));
        assertThat(initKey(missingKeyEtc, SERVICE_ACCOUNT)).isOne();

        // Directory masquerading as local.yaml is refused
        Path dirLocalEtc = Files.createDirectory(temp.resolve("dir-local-etc"));
        Path dirLocalKeys = Files.createDirectory(dirLocalEtc.resolve("attachment-keys"));
        writeAttachmentSettings(dirLocalEtc.resolve(SETTINGS), attDir, dirLocalKeys);
        Files.createDirectory(dirLocalEtc.resolve(LOCAL));
        assertThat(initKey(dirLocalEtc, SERVICE_ACCOUNT)).isOne();

        // Multi-document local.yaml with conflicting duplicate target key is refused
        Path dupMultiDocEtc = Files.createDirectory(temp.resolve("dup-multi-doc-etc"));
        Path dupMultiDocKeys = Files.createDirectory(dupMultiDocEtc.resolve("attachment-keys"));
        writeAttachmentSettings(dupMultiDocEtc.resolve(SETTINGS), attDir, dupMultiDocKeys);
        Files.writeString(dupMultiDocEtc.resolve(LOCAL),
                "ledger.attachments.active-key-id: key-1111111111111111\n---\nledger.attachments.active-key-id: key-2222222222222222\n");
        assertThat(initKey(dupMultiDocEtc, SERVICE_ACCOUNT)).isOne();
        assertThat(output.getErr()).contains("Refused conflicting duplicate setting 'ledger.attachments.active-key-id'")
                .contains("local.yaml");

        // Multi-document local.yaml with conditional activation is refused
        Path condMultiDocEtc = Files.createDirectory(temp.resolve("cond-multi-doc-etc"));
        Path condMultiDocKeys = Files.createDirectory(condMultiDocEtc.resolve("attachment-keys"));
        writeAttachmentSettings(condMultiDocEtc.resolve(SETTINGS), attDir, condMultiDocKeys);
        Files.writeString(condMultiDocEtc.resolve(LOCAL),
                "a: 1\n---\nspring:\n  config:\n    activate:\n      on-profile: prod\nb: 2\n");
        assertThat(initKey(condMultiDocEtc, SERVICE_ACCOUNT)).isOne();
        assertThat(output.getErr()).contains("Refused multi-document YAML with conditional activation in local.yaml");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9164")
    @Test
    void acceptsUnconditionalMultiDocumentLocalYamlWithoutConflictingTargetKeys(CapturedOutput output) throws IOException {
        Path dump = dumpProgram("exit 0", "exit /b 0");
        Path attDir = Files.createDirectory(temp.resolve("multi-att"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        Files.writeString(settings.resolve(SETTINGS), """
                ledger.jdbc.url: '%s'
                ledger.jdbc.username: '%s'
                ledger.schema.name: 'ledger'
                ledger.attachments.directory: '%s'
                ledger.attachments.key-directory: '%s'
                """.formatted(URL, APP, attDir.toString().replace('\\', '/'), keyDir.toString().replace('\\', '/')));
        // Real production layout: active-key-id in doc 1, OAuth settings in doc 2 (no DB keys in local.yaml)
        Files.writeString(settings.resolve(LOCAL), """
                ledger.attachments.active-key-id: 'key-0123456789abcdef'
                ---
                ledger:
                  mcp:
                    oauth:
                      enabled: true
                  admin:
                    oauth:
                      enabled: true
                """);

        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        assertThat(initKey(settings, SERVICE_ACCOUNT)).isZero();
        assertThat(output.getErr()).isEmpty();

        // Non-conflicting DB override in doc 2 alongside attachment key in doc 1 succeeds and overrides application.yaml
        Files.writeString(settings.resolve(LOCAL), """
                ledger.attachments.active-key-id: 'key-0123456789abcdef'
                ---
                ledger:
                  jdbc:
                    username: overridden_app
                """);
        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isOne();
        assertThat(output.getErr()).contains("differ from the effective database settings");
        assertThat(provision(dump, OWNER, URL, "overridden_app", UUID.randomUUID().toString())).isZero();
        assertThat(privateDirectory.resolve("settings.properties")).content().contains("appAccount=overridden_app");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9165")
    @ParameterizedTest
    @ValueSource(strings = {
        "ledger.attachments.active-key-id: '   '\n",
        "ledger.admin.sign-in: token\n---\nledger.mcp.oauth.enabled: false\n",
        "# --- comment header\nledger.admin.sign-in: token\n...\n",
        "{ledger.admin.sign-in: token}\n"
    })
    @DisplayName("init-attachment-key appends active-key-id as a separate YAML document so re-parsing, idempotent re-runs, and host-update plan all succeed")
    void initAttachmentKeyAppendsValidSeparateDocumentAcrossYamlForms(String existingLocal, CapturedOutput output)
            throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("yaml-forms-att"));
        Path keyDir = Files.createDirectory(settings.resolve("attachment-keys"));
        Files.writeString(settings.resolve(SETTINGS), """
                ledger.jdbc.url: '%s'
                ledger.jdbc.username: '%s'
                ledger.schema.name: 'ledger'
                ledger.attachments.directory: '%s'
                ledger.attachments.key-directory: '%s'
                """.formatted(URL, APP, attDir.toString().replace('\\', '/'), keyDir.toString().replace('\\', '/')));
        Files.writeString(settings.resolve(LOCAL), existingLocal);

        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));
        writeFakeAppJar(installed.resolve(DeployLayout.CLI_JAR), List.of("db/V1__init.sql"));
        Path candidate = Files.createDirectory(temp.resolve("yaml-forms-candidate"));
        for (String jar : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            writeFakeAppJar(candidate.resolve(jar), List.of("db/V1__init.sql", "db/V2__next.sql"));
        }

        HostAccounts accounts = serviceAccountsMatching(settings);
        assertThat(initKey(accounts, settings)).isZero();
        String written = Files.readString(settings.resolve(LOCAL));
        assertThat(written).contains("\n---\n# Added by setup:");

        var docs = new YamlPropertySourceLoader().load("local", new FileSystemResource(settings.resolve(LOCAL)));
        assertThat(docs).isNotEmpty();
        assertThat(docs.getLast().getProperty("ledger.attachments.active-key-id")).asString()
                .matches("key-[0-9a-f]{16}");

        // Second init-attachment-key call is idempotent and does not fail YAML parsing or rewrite the file
        assertThat(initKey(accounts, settings)).isZero();
        assertThat(Files.readString(settings.resolve(LOCAL))).isEqualTo(written);

        // host-update plan loads local.yaml cleanly and reports MIGRATE
        assertThat(plan(candidate)).isZero();
        assertThat(output.getOut()).contains("MIGRATE");
        assertThat(output.getErr()).isEmpty();
    }

    private static void writeFakeAppJar(Path target, List<String> migrations) throws IOException {
        ByteArrayOutputStream dbJarBytes = new ByteArrayOutputStream();
        try (ZipOutputStream dbJar = new ZipOutputStream(dbJarBytes)) {
            for (String migration : migrations) {
                dbJar.putNextEntry(new ZipEntry(migration));
                dbJar.write(("SELECT 1; -- " + migration + "\n").getBytes(UTF_8));
                dbJar.closeEntry();
            }
            dbJar.putNextEntry(new ZipEntry(GrantApplier.TEMPLATE));
            dbJar.write("GRANT SELECT;".getBytes(UTF_8));
            dbJar.closeEntry();
        }
        try (ZipOutputStream appJar = new ZipOutputStream(Files.newOutputStream(target))) {
            appJar.putNextEntry(new ZipEntry("BOOT-INF/lib/ledger-database-15.0.4.jar"));
            appJar.write(dbJarBytes.toByteArray());
            appJar.closeEntry();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9719")
    @Test
    @ExtendWith(EnglishMessages.class)
    @DisplayName("a wrong host-update command line is a usage error (exit 2) with the message of its reason and the usage line of host-update, before anything is read or written")
    void aWrongCommandLineIsAUsageError(CapturedOutput output) {
        String usageLine = "host-update provision --lib=<dir> --etc=<dir> --driver-jar=<file>";

        assertThat(HostUpdateRun.run("host-update")).isEqualTo(ExitStatus.USAGE.code());
        assertThat(output.getErr()).contains("A required argument is missing.").contains(usageLine);

        assertThat(HostUpdateRun.run("host-update", "unknown")).isEqualTo(ExitStatus.USAGE.code());
        assertThat(output.getErr()).contains("Unknown host-update operation.");

        // the positional form of the earlier releases is no command line of host-update
        assertThat(HostUpdateRun.run("host-update", "backup", installed.toString(), temp.toString()))
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(output.getErr()).contains("Too many arguments.");

        // an option of another operation, and a Spring property, which nothing reads without the context
        assertThat(HostUpdateRun.run(HostUpdateRun.line("plan", "lib", installed, "candidate", temp, "etc", settings,
                "backup", temp))).isEqualTo(ExitStatus.USAGE.code());
        assertThat(HostUpdateRun.run(HostUpdateRun.line("backup", "lib", installed, "backup", temp,
                "ledger.secrets.home", temp))).isEqualTo(ExitStatus.USAGE.code());
        assertThat(output.getErr()).contains("Unknown option.");

        assertThat(HostUpdateRun.run(HostUpdateRun.line("migrate", "lib", installed))).isEqualTo(ExitStatus.USAGE.code());
        assertThat(HostUpdateRun.run(HostUpdateRun.with(HostUpdateRun.line("plan", "candidate", temp, "etc", settings),
                "--lib"))).isEqualTo(ExitStatus.USAGE.code());
        assertThat(output.getErr()).contains("An option needs a value");

        // a password in the JDBC URL is refused as on every command line of the tool, and never repeated
        assertThat(HostUpdateRun.run(provisionLine(temp, OWNER, URL + "?password=on-the-command-line", APP)))
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(output.getAll()).doesNotContain("on-the-command-line");

        assertThat(output.getOut()).isEmpty();
        assertThat(privateDirectory).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9720")
    @Test
    @DisplayName("the refusals of host-update are in the language of the machine: Korean for a usage error; a failed step names its reason once, after host-update:")
    void theRefusalsAreLocalized(CapturedOutput output) {
        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
            assertThat(HostUpdateRun.run("host-update")).isEqualTo(ExitStatus.USAGE.code());
            assertThat(output.getErr()).contains("필요한 인자가 없습니다.").contains("host-update provision --lib=<디렉터리>");

            assertThat(backup(temp.resolve("backup-of-a-host-never-provisioned"))).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(output.getErr()).contains("host-update: Automatic schema migration is not configured");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    private void assertNoTemporaryPassfiles() throws IOException {
        try (var files = Files.list(privateDirectory)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList())
                    .containsExactlyInAnyOrder("postgresql.jar", "owner-password", "settings.properties");
        }
    }

    private Path dumpProgram(String shell, String batch) throws IOException {
        if (temp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Path program = Files.writeString(temp.resolve("pg_dump"), "#!/bin/sh\nset -eu\n" + shell + "\n");
            return Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"));
        }
        return Files.writeString(temp.resolve("pg_dump.cmd"), "@echo off\r\n" + batch.replace("\n", "\r\n") + "\r\n");
    }

    private String[] provisionLine(Path dump, String owner, String url, String app) {
        return HostUpdateRun.line("provision", "lib", installed, "etc", settings, "driver-jar", PostgresDriverJar.path(),
                "pg-dump", dump, "owner-account", owner, "jdbc-url", url, "app-account", app);
    }

    private int provision(Path dump, String owner, String url, String app, String secret) {
        return HostUpdateRun.run(() -> new ByteArrayInputStream((secret + "\n").getBytes(UTF_8)),
                HostUpdateRun.with(provisionLine(dump, owner, url, app), "--stdin"));
    }

    private int plan(Path candidate) {
        return HostUpdateRun.run(HostUpdateRun.line("plan", "lib", installed, "candidate", candidate, "etc", settings));
    }

    private int backup(Path backup) {
        return HostUpdateRun.run(HostUpdateRun.line("backup", "lib", installed, "backup", backup));
    }

    private int migrate(Path candidate, Path backup) {
        return HostUpdateRun.run(HostUpdateRun.line("migrate", "lib", installed, "candidate", candidate, "backup", backup));
    }

    private static int initKey(Path etc, String serviceAccount) {
        return HostUpdateRun.run(HostUpdateRun.line("init-attachment-key", "etc", etc, "service-account", serviceAccount));
    }

    private static int initKey(HostAccounts accounts, Path etc) {
        return HostUpdateRun.run(InputStream::nullInputStream, accounts, HostDatabaseUpdate::writePinned,
                HostUpdateRun.line("init-attachment-key", "etc", etc, "service-account", SERVICE_ACCOUNT));
    }

    private static HostAccounts serviceAccountsMatching(Path reference) throws IOException {
        UserPrincipal owner;
        GroupPrincipal group;
        if (FileKind.of(reference) == FileKind.POSIX) {
            PosixAccess.State state = PosixAccess.read(reference);
            owner = state.owner();
            group = state.group();
        } else {
            owner = () -> SERVICE_ACCOUNT;
            group = () -> SERVICE_ACCOUNT;
        }
        return new HostAccounts() {
            @Override
            public UserPrincipal user(FileSystem fs, String name) {
                assertThat(name).isEqualTo(SERVICE_ACCOUNT);
                return owner;
            }

            @Override
            public UserPrincipal wellKnown(FileSystem fs, WellKnownAccount account) {
                throw new UnsupportedOperationException();
            }

            @Override
            public GroupPrincipal group(FileSystem fs, String name) {
                assertThat(name).isEqualTo(SERVICE_ACCOUNT);
                return group;
            }
        };
    }


    private static void writeAttachmentSettings(Path path, Path attachmentDir, Path keyDir) throws IOException {
        Files.writeString(path, """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attachmentDir.toString().replace('\\', '/'), keyDir.toString().replace('\\', '/')));
    }

    private static void writeSettings(Path path, String url, String app, String schema) throws IOException {
        Files.writeString(path, """
                ledger.jdbc.url: '%s'
                ledger.jdbc.username: '%s'
                ledger.schema.name: '%s'
                """.formatted(url, app, schema));
    }
}
