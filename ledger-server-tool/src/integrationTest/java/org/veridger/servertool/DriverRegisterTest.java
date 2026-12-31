// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.commandline.testing.StoredSecrets;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.testplatform.database.CommitRefusingDataSource;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.TestDatabaseSettings;

/**
 * CLI-014 (the CLI part of DRV-001 to DRV-005, DRV-017, DRV-020, DRV-023) and CLI-043: {@code driver-register}. The checks are
 * those of the admin web driver page (the shared {@code DriverRegistrar}); the test driver is the PostgreSQL JDBC driver jar of
 * the test database ({@link PostgresDriverJar}), copied into the allowed directory of the test. The registration only asks the
 * driver whether it accepts the URL; it does not connect. Without a registered driver (the state of a new installation) the
 * command works: it needs no database.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class DriverRegisterTest {

    private static final String DRIVER = PostgresDriverJar.DRIVER_CLASS;
    /** A marker that no output may show (it is the stored password; the registration never connects with it). */
    private static final String PASSWORD = "Db-Password-4711-unique";

    @TempDir
    Path directory;

    private Path root;
    private Path drivers;
    private Path file;
    private Path jar;

    @BeforeEach
    void layout() throws Exception {
        root = directory.toRealPath();
        drivers = OwnerOnlyFiles.restrict(Files.createDirectories(root.resolve("drivers"))).toRealPath();
        file = root.resolve("config").resolve("jdbc-driver.yaml");
        jar = OwnerOnlyFiles.copy(PostgresDriverJar.path(), drivers.resolve("postgresql.jar")).toRealPath();
        // the password is a secret of the store (the folder common), never an option of the command line
        StoredSecrets.store(root.resolve("secrets"), "common", "ledger.jdbc.password", PASSWORD);
    }

    /** The JDBC URL of the test database: the driver of the jar accepts it (the registration does not connect). */
    private static String databaseUrl() {
        return TestDatabaseSettings.fromSystemProperties().url();
    }

    private static String slashed(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    private Cli configured(Cli cli, String url) {
        return cli.withArguments("--ledger.cli.driver.file=" + slashed(file), "--ledger.cli.driver.directory=" + slashed(drivers),
                "--ledger.jdbc.url=" + url).asProcessUser("alice");
    }

    private Outcome register(Cli cli, RecordingOutput output, String jarPath) {
        return configured(cli, databaseUrl()).run(root.resolve("secrets"), null, output, "driver-register", "--jar=" + jarPath,
                "--class=" + DRIVER);
    }

    private static Outcome register(OpenCli program, RecordingOutput output, String jarPath, String className) {
        return program.run(output, "driver-register", "--jar=" + jarPath, "--class=" + className);
    }

    /** The program with the settings of the driver, for a test of more than one registration. */
    private OpenCli open(Cli cli) {
        return configured(cli, databaseUrl()).open(root.resolve("secrets"));
    }

    private static String sha256(Path path) throws IOException, NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private Optional<DriverRegistrationFile.Entry> registered() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DriverRegistrationFile.Location.class, () -> new DriverRegistrationFile.Location(file));
            context.register(DriverRegistrationFile.class);
            context.refresh();
            return context.getBean(DriverRegistrationFile.class).read();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8963")
    @Test
    @DisplayName("CLI-014/DRV-001 driver-register works without any registered driver: the registration holds the real path, the class, the SHA-256 of the jar (equal to an independent digest) and the time in UTC (ending in Z); the output shows path, class and digest and never the database password")
    void registersADriver(Cli cli, CapturedOutput captured) throws Exception {
        RecordingOutput output = new RecordingOutput();
        Instant before = Instant.now().minus(Duration.ofMinutes(1));

        Outcome result = register(cli, output, jar.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        DriverRegistrationFile.Entry entry = registered().orElseThrow();
        assertThat(entry.jar()).isEqualTo(jar.toString());
        assertThat(entry.className()).isEqualTo(DRIVER);
        assertThat(entry.sha256()).isEqualTo(sha256(jar));
        assertThat(entry.registeredAt()).isBetween(before, Instant.now().plus(Duration.ofMinutes(1)));
        assertThat(Files.readString(file)).containsPattern("registered-at: \"[0-9T:.-]+Z\"");
        assertThat(output.info()).contains(jar.toString()).contains(DRIVER).contains(sha256(jar));
        assertThat(Files.readString(file)).doesNotContain(PASSWORD);
        assertThat(output.info()).doesNotContain(PASSWORD);
        assertThat(captured.getAll()).doesNotContain(PASSWORD);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8964")
    @Test
    @DisplayName("CLI-014/DRV-002 a jar that does not exist, a directory, a relative path, or a path outside the allowed directory is DRIVER_INVALID (exit 1) and nothing is stored; a path with .. that leaves the allowed directory is outside, one that stays inside is its real path (changed by cli2: the CLI resolves .. and links as the admin web does, ADM-060)")
    void refusesUnusablePaths(Cli cli) throws Exception {
        Path outside = OwnerOnlyFiles.copy(PostgresDriverJar.path(), OwnerOnlyFiles.restrict(
                Files.createDirectories(root.resolve("outside"))).resolve("postgresql.jar"));
        Files.createDirectories(drivers.resolve("sub"));
        try (OpenCli program = open(cli)) {
            for (String path : List.of(drivers.resolve("missing.jar").toString(), drivers.toString(), "postgresql.jar",
                    outside.toString(), drivers.resolve("..").resolve("outside").resolve("postgresql.jar").toString())) {
                Outcome result = register(program, new RecordingOutput(), path, DRIVER);

                assertThat(result.exitCode()).as(path).isEqualTo(ExitStatus.FAILURE.code());
                assertThat(result.code()).as(path).contains(ServerErrorCode.DRIVER_INVALID);
                assertThat(file).as(path).doesNotExist();
            }

            Outcome inside = register(program, new RecordingOutput(),
                    drivers.resolve("sub").resolve("..").resolve("postgresql.jar").toString(), DRIVER);

            assertThat(inside.exitCode()).isZero();
            assertThat(registered().orElseThrow().jar()).isEqualTo(jar.toString());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8965")
    @Test
    @DisplayName("CLI-014/DRV-003 a text file renamed .jar, an empty file and a truncated jar are DRIVER_INVALID (exit 1) and nothing is stored")
    void refusesFilesThatAreNoArchives(Cli cli) throws Exception {
        byte[] whole = Files.readAllBytes(jar);
        Path text = OwnerOnlyFiles.write(drivers.resolve("text.jar"), "this is not a zip".getBytes(StandardCharsets.UTF_8));
        Path empty = OwnerOnlyFiles.write(drivers.resolve("empty.jar"), new byte[0]);
        Path truncated = OwnerOnlyFiles.write(drivers.resolve("truncated.jar"), Arrays.copyOf(whole, 1000));
        try (OpenCli program = open(cli)) {
            for (Path bad : List.of(text, empty, truncated)) {
                Outcome result = register(program, new RecordingOutput(), bad.toString(), DRIVER);

                assertThat(result.exitCode()).as(bad.toString()).isEqualTo(ExitStatus.FAILURE.code());
                assertThat(result.code()).as(bad.toString()).contains(ServerErrorCode.DRIVER_INVALID);
                assertThat(file).as(bad.toString()).doesNotExist();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8966")
    @Test
    @DisplayName("CLI-014/DRV-004 a class that is not in the jar, a class that is no java.sql.Driver, and a blank class are refused (exit 1; the blank one as a usage error) and nothing is stored; the reason is in the log, the text is the fixed one of the admin web (changed by cli2: one text for the three cases, ADM-060)")
    void refusesWrongClasses(Cli cli, CapturedOutput captured) {
        try (OpenCli program = open(cli)) {
            for (String className : List.of(PostgresDriverJar.MISSING_CLASS, PostgresDriverJar.NOT_A_DRIVER_CLASS,
                    "java.lang.String")) {
                Outcome result = register(program, new RecordingOutput(), jar.toString(), className);

                assertThat(result.exitCode()).as(className).isEqualTo(ExitStatus.FAILURE.code());
                assertThat(result.code()).as(className).contains(ServerErrorCode.DRIVER_INVALID);
                assertThat(file).as(className).doesNotExist();
            }
            assertThat(captured.getAll()).contains("was refused by the loader");

            Outcome blank = register(program, new RecordingOutput(), jar.toString(), " ");

            assertThat(blank.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(blank.code()).contains(ErrorCode.MISSING_OPTION_VALUE);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8967")
    @Test
    @DisplayName("CLI-014/DRV-005 a driver that does not accept the configured JDBC URL is DRIVER_INVALID (exit 1); the password in the URL appears in no output, no log and no file")
    void refusesADriverThatDoesNotAcceptTheUrl(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();

        // a URL of another DBMS: the PostgreSQL driver does not accept it
        // the URL with a password in it is a setting of the operator's file: the runner refuses it as an option
        Path home = root.resolve("home");
        StoredSecrets.settings(home, "ledger.jdbc.url: \"jdbc:other://db.example/ledger?password=secret-value\"\n");
        Outcome result = cli.withArguments("--ledger.cli.driver.file=" + slashed(file),
                        "--ledger.cli.driver.directory=" + slashed(drivers), "--ledger.secrets.home=" + slashed(home))
                .asProcessUser("alice")
                .run(root.resolve("secrets"), null, output, "driver-register", "--jar=" + jar, "--class=" + DRIVER);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.DRIVER_INVALID);
        assertThat(file).doesNotExist();
        assertThat(captured.getAll()).doesNotContain("secret-value").doesNotContain(PASSWORD);
        assertThat(output.info()).doesNotContain("secret-value");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8968")
    @Test
    @DisplayName("CLI-014/DRV-023 a refused registration leaves an existing valid registration byte-identical")
    void aRefusalLeavesTheFileAsItWas(Cli cli) throws Exception {
        try (OpenCli program = open(cli)) {
            assertThat(register(program, new RecordingOutput(), jar.toString(), DRIVER).exitCode()).isZero();
            byte[] before = Files.readAllBytes(file);

            Outcome result = register(program, new RecordingOutput(), jar.toString(), PostgresDriverJar.MISSING_CLASS);

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(Files.readAllBytes(file)).isEqualTo(before);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8969")
    @Test
    @DisplayName("CLI-014/DRV-020 a second registration replaces the first (no temporary file is left in the directory of the registration)")
    void aSecondRegistrationReplacesTheFirst(Cli cli) throws Exception {
        Path other = OwnerOnlyFiles.copy(PostgresDriverJar.path(), drivers.resolve("postgresql-copy.jar")).toRealPath();
        try (OpenCli program = open(cli)) {
            assertThat(register(program, new RecordingOutput(), jar.toString(), DRIVER).exitCode()).isZero();

            Outcome second = register(program, new RecordingOutput(), other.toString(), DRIVER);

            assertThat(second.exitCode()).isZero();
            assertThat(registered().orElseThrow().jar()).isEqualTo(other.toString());
            try (var entries = Files.list(file.getParent())) {
                assertThat(entries.toList()).containsExactly(file);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8970")
    @Test
    @RequiresPosixPermissions
    @DisplayName("CLI-014/DRV-020 on a POSIX file system the registration file is readable by the owner and the group only (rw-r-----)")
    void theFileIsNotWiderThan0640(Cli cli) throws Exception {
        Outcome result = register(cli, new RecordingOutput(), jar.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-r-----");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8971")
    @Test
    @RequiresPosixPermissions
    @DisplayName("CLI-014/DRV-017 (changed by SFR-030) a jar in a directory that the group can write is registered as it is (the personal edition does not look at who may write the jar or its directory)")
    void acceptsALooseDirectory(Cli cli) throws Exception {
        Path loose = Files.createDirectories(drivers.resolve("loose"));
        Path inLoose = OwnerOnlyFiles.copy(PostgresDriverJar.path(), loose.resolve("postgresql.jar")).toRealPath();
        Files.setPosixFilePermissions(loose, PosixFilePermissions.fromString("rwxrwx---"));

        Outcome accepted = register(cli, new RecordingOutput(), inLoose.toString());

        assertThat(accepted.exitCode()).isZero();
        assertThat(file).exists();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8972")
    @Test
    @DisplayName("CLI-043 when the ledger database is reachable the registration is recorded in the owner audit trail as DRIVER_REGISTERED with the actor cli:<user>, the class as subject and the jar and the digest in the detail")
    void auditsTheRegistration(Cli cli) throws Exception {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            Outcome result = configured(cli, databaseUrl()).withDatabase(database.dataSource())
                    .run(root.resolve("secrets"), null, new RecordingOutput(), "driver-register", "--jar=" + jar,
                            "--class=" + DRIVER);

            assertThat(result.exitCode()).isZero();
            List<Map<String, @Nullable Object>> audit = database.jdbc()
                    .sql("SELECT actor, operation, subject, detail FROM owner_audit").query().listOfRows();
            assertThat(audit).hasSize(1);
            assertThat(audit.getFirst().get("actor")).isEqualTo("cli:alice");
            assertThat(audit.getFirst().get("operation")).isEqualTo("DRIVER_REGISTERED");
            assertThat(audit.getFirst().get("subject")).isEqualTo(DRIVER);
            assertThat(Objects.requireNonNull(audit.getFirst().get("detail")).toString()).contains(jar.toString()).contains(sha256(jar));
            assertThat(registered()).isPresent();
        }
    }

    /** The temporary files the registration leaves next to the file when it is interrupted. */
    private List<Path> temporaryFiles() throws IOException {
        try (Stream<Path> entries = Files.list(file.getParent())) {
            return entries.filter(entry -> entry.getFileName().toString().startsWith("..jdbc-driver-")).toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8973")
    @Test
    @DisplayName("CLI-PRN-01 (F3) a transaction whose commit fails (the connection refuses it) leaves the registration file as the first registration wrote it, with no temporary file and no audit row of the failed run: DATABASE_FAILED, exit 1")
    void aFailedCommitLeavesTheFile(Cli cli) throws Exception {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            Outcome first = configured(cli, databaseUrl()).withDatabase(database.dataSource())
                    .run(root.resolve("secrets"), null, new RecordingOutput(), "driver-register", "--jar=" + jar, "--class=" + DRIVER);
            assertThat(first.exitCode()).isZero();
            byte[] written = Files.readAllBytes(file);

            Outcome second = configured(cli, databaseUrl()).withDatabase(CommitRefusingDataSource.around(database.dataSource()))
                    .run(root.resolve("secrets"), null, new RecordingOutput(), "driver-register", "--jar=" + jar, "--class=" + DRIVER);

            assertThat(second.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(second.code()).contains(ServerErrorCode.DATABASE_FAILED);
            assertThat(Files.readAllBytes(file)).as("the file of the first registration").isEqualTo(written);
            assertThat(temporaryFiles()).isEmpty();
            assertThat(database.jdbc().sql("SELECT operation FROM owner_audit").query().listOfRows())
                    .as("the row of the failed run was rolled back")
                    .hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8974")
    @Test
    @DisplayName("CLI-PRN-02 (F3) a registration file that cannot be replaced after the commit (its path is a directory that holds a file) is DRIVER_FILE_FAILED naming the path (exit 1): the audit row of the attempt is committed, the directory is as it was, no temporary file is left")
    void aMoveThatFailsIsAnErrorAndTheAttemptIsDocumented(Cli cli) throws Exception {
        Files.createDirectories(file);
        Files.writeString(file.resolve("keep.txt"), "kept");
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            Outcome result = configured(cli, databaseUrl()).withDatabase(database.dataSource())
                    .run(root.resolve("secrets"), null, new RecordingOutput(), "driver-register", "--jar=" + jar, "--class=" + DRIVER);

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ServerErrorCode.DRIVER_FILE_FAILED);
            assertThat(result.refusal().orElseThrow().arguments()).containsExactly(file.toString());
            assertThat(Files.isDirectory(file)).isTrue();
            assertThat(Files.readString(file.resolve("keep.txt"))).isEqualTo("kept");
            assertThat(temporaryFiles()).isEmpty();
            List<Map<String, @Nullable Object>> audit = database.jdbc()
                    .sql("SELECT actor, operation, subject FROM owner_audit").query().listOfRows();
            assertThat(audit).as("the committed row records the attempt").hasSize(1);
            assertThat(audit.getFirst().get("operation")).isEqualTo("DRIVER_REGISTERED");
            assertThat(audit.getFirst().get("subject")).isEqualTo(DRIVER);
        }
    }
}
