// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.TestDatabaseSettings;

/**
 * {@code driver-register} on a run of the installer that was interrupted (the registration file is there, the
 * ledger schema is not migrated or was dropped). The command used to fail with DATABASE_FAILED because it wrote its audit row
 * through the ledger schema ({@code relation "id_counter" does not exist}). Now the registration file is replaced, the command
 * says that the audit row is still to come, and {@code migrate} and {@code setup} record it.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class DriverBeforeMigrateTest {

    private static final String DRIVER = PostgresDriverJar.DRIVER_CLASS;
    private static final String DOWN = "jdbc:postgresql://127.0.0.1:1/none";
    private static final String REGISTERED = "SELECT actor, subject, detail FROM owner_audit WHERE operation = 'DRIVER_REGISTERED'";

    @TempDir
    Path directory;

    private Path root;
    private Path drivers;
    private Path file;
    private Path jar;
    private TestLedgerDatabase database;

    @BeforeEach
    void layout() throws Exception {
        root = directory.toRealPath();
        drivers = OwnerOnlyFiles.restrict(Files.createDirectories(root.resolve("drivers"))).toRealPath();
        file = root.resolve("config").resolve("jdbc-driver.yaml");
        jar = OwnerOnlyFiles.copy(PostgresDriverJar.path(), drivers.resolve("postgresql.jar")).toRealPath();
        // an upgrade is pending: migrate has the newest schema file to apply
        database = TestLedgerDatabase.oneFileBehind();
    }

    @AfterEach
    void close() {
        database.close();
    }

    private static String slashed(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    private Cli configured(Cli cli, String url) {
        return cli.withArguments("--ledger.cli.driver.file=" + slashed(file), "--ledger.cli.driver.directory=" + slashed(drivers),
                "--ledger.jdbc.url=" + url,
                "--ledger.schema.name=" + database.schemaName())
                .asProcessUser("alice");
    }

    /** The first registration of a new installation: the driver is not registered yet, so no command has a database. */
    private void registeredOnce(Cli cli) {
        Outcome first = configured(cli, TestDatabaseSettings.fromSystemProperties().url()).run(root.resolve("secrets"), null,
                new RecordingOutput(), "driver-register", "--jar=" + jar, "--class=" + DRIVER);
        assertThat(first.exitCode()).as("the first registration").isZero();
    }

    private Outcome registerAgain(Cli cli, RecordingOutput output) {
        return configured(cli, TestDatabaseSettings.fromSystemProperties().url()).withDatabase(database.dataSource())
                .run(root.resolve("secrets"), null, output, "driver-register", "--jar=" + jar, "--class=" + DRIVER);
    }

    private Cli onTheLedger(Cli cli) {
        return configured(cli, TestDatabaseSettings.fromSystemProperties().url()).withDatabase(database.dataSource())
                .withApplicationAccount(database.applicationDataSource(true));
    }

    private Outcome run(Cli cli, String... command) {
        return onTheLedger(cli).run(root.resolve("secrets"), null, new RecordingOutput(), command);
    }

    private DriverRegistrationFile.Entry registered() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DriverRegistrationFile.Location.class, () -> new DriverRegistrationFile.Location(file));
            context.register(DriverRegistrationFile.class);
            context.refresh();
            return context.getBean(DriverRegistrationFile.class).read().orElseThrow();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8958")
    @Test
    @DisplayName("driver-register again on a database whose schema is not migrated (dropped): exit 0, the file is replaced, the output says that migrate or setup records the audit row; no error is swallowed")
    void drv01_registersBeforeTheSchemaExists(Cli cli) {
        database.close();
        database = TestLedgerDatabase.empty();
        registeredOnce(cli);
        var firstTime = registered().registeredAt();
        RecordingOutput output = new RecordingOutput();

        Outcome again = registerAgain(cli, output);

        assertThat(again.failure()).isNull();
        assertThat(again.exitCode()).isZero();
        assertThat(registered().registeredAt()).isAfterOrEqualTo(firstTime);
        assertThat(output.info()).contains(jar.toString()).contains(DRIVER).contains("migrate or setup records it");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8959")
    @Test
    @DisplayName("setup after it (and migrate in another run) records one DRIVER_REGISTERED row for the registration (actor cli:<user>, the class, jar, digest and registered_at), a second run adds none")
    void drv02_setupAndMigrateRecordThePendingRegistration(Cli cli) {
        registeredOnce(cli);
        registerAgain(cli, new RecordingOutput());

        Outcome setup = run(cli, "setup", "--app-account=" + database.appAccount());

        assertThat(setup.exitCode()).isZero();
        List<Map<String, @Nullable Object>> rows = database.jdbc().sql(REGISTERED).query().listOfRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().get("actor")).isEqualTo("cli:alice");
        assertThat(rows.getFirst().get("subject")).isEqualTo(DRIVER);
        assertThat(Objects.requireNonNull(rows.getFirst().get("detail")).toString()).contains("jar=" + jar).contains("sha256=" + registered().sha256())
                .contains("registered_at=" + registered().registeredAt());
        assertThat(database.jdbc().sql("SELECT COUNT(*) AS n FROM owner_audit WHERE operation = 'CODE_SET'")
                .query().singleRow().get("n")).isEqualTo(14L);
        // the second setup and the migrate after it
        try (OpenCli program = onTheLedger(cli).open(root.resolve("secrets"), null, new RecordingOutput(),
                "setup", "--app-account=" + database.appAccount())) {
            assertThat(program.run(new RecordingOutput(), "migrate").exitCode()).isZero();
        }
        assertThat(database.jdbc().sql(REGISTERED).query().listOfRows()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8960")
    @Test
    @DisplayName("migrate alone records the pending registration too")
    void drv02_migrateRecordsIt(Cli cli) {
        registeredOnce(cli);
        registerAgain(cli, new RecordingOutput());

        Outcome migrate = run(cli, "migrate");

        assertThat(migrate.exitCode()).isZero();
        assertThat(database.jdbc().sql(REGISTERED).query().listOfRows()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8961")
    @Test
    @DisplayName("a registration whose audit row was written at once (a migrated schema) is not recorded a second time by setup")
    void drv03_noSecondRow(Cli cli) {
        // the ledger was migrated before the driver was registered
        database.close();
        database = TestLedgerDatabase.migrated();
        registeredOnce(cli);
        RecordingOutput output = new RecordingOutput();
        assertThat(registerAgain(cli, output).exitCode()).isZero();
        assertThat(output.info()).doesNotContain("migrate or setup records it");
        assertThat(database.jdbc().sql(REGISTERED).query().listOfRows()).hasSize(1);

        Outcome setup = run(cli, "setup", "--app-account=" + database.appAccount());

        assertThat(setup.exitCode()).isZero();
        assertThat(database.jdbc().sql(REGISTERED).query().listOfRows()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8962")
    @Test
    @DisplayName("a database that cannot be reached is no deferral: DATABASE_FAILED (exit 1), the registration file as it was")
    void drv04_unreachableIsAFailure(Cli cli) throws Exception {
        registeredOnce(cli);
        byte[] written = Files.readAllBytes(file);

        Outcome again = configured(cli, DOWN).withDatabase(goesDownAtTheSchemaCheck())
                .run(root.resolve("secrets"), null, new RecordingOutput(), "driver-register", "--jar=" + jar,
                        "--class=" + DRIVER);

        assertThat(again.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(again.code()).contains(ServerErrorCode.DATABASE_FAILED);
        assertThat(Files.readAllBytes(file)).isEqualTo(written);
    }

    /**
     * A database that goes down when the command looks at the schema: it serves every connection (the start of the program needs
     * some) except the ones that the schema check asks for, which are refused as a host that nobody listens at refuses them.
     */
    private DataSource goesDownAtTheSchemaCheck() {
        DataSource real = database.dataSource();
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (_, method, arguments) -> {
                    if ("getConnection".equals(method.getName()) && StackWalker.getInstance().walk(frames -> frames
                            .anyMatch(frame -> SchemaVerifier.class.getName().equals(frame.getClassName())))) {
                        throw new SQLException("connection refused");
                    }
                    try {
                        return method.invoke(real, arguments);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
