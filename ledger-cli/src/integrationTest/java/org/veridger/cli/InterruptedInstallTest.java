// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.PostgresDriverJar;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.RequiresOwnerOnlyStorage;
import org.veridger.cli.support.ScriptedSecretInput;
import org.veridger.testing.OwnerOnlyFiles;

/**
 * INS-039: an installation that stopped after the driver was registered (the registration file exists, the database password
 * is not stored yet, the database may even be down) is repaired by running the installer again: the commands that do not use
 * the ledger database ({@code secret-set}, {@code token-generate}, {@code render-deploy}, {@code mcp-check}) start whatever is
 * registered, and only {@code migrate} and the other ledger commands connect.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class InterruptedInstallTest {

    /** A PostgreSQL that nobody listens at (port 1): any connection of a command that makes the database beans fails. */
    private static final String DOWN = "jdbc:postgresql://127.0.0.1:1/none";

    @TempDir
    Path directory;

    private Path root;
    private Path file;
    private Path drivers;

    @BeforeEach
    void layout(Cli cli) throws Exception {
        root = directory.toRealPath();
        drivers = OwnerOnlyFiles.restrict(Files.createDirectories(root.resolve("drivers"))).toRealPath();
        file = root.resolve("config").resolve("jdbc-driver.yaml");
        Path jar = OwnerOnlyFiles.copy(PostgresDriverJar.path(), drivers.resolve("postgresql.jar")).toRealPath();
        Outcome registered = configured(cli).asProcessUser("alice").run(root.resolve("secrets"), null, new RecordingOutput(),
                "driver-register", "--jar=" + jar, "--class=" + PostgresDriverJar.DRIVER_CLASS);
        assertThat(registered.exitCode()).as("the driver is registered").isZero();
    }

    private static String slashed(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    /** The state of the interrupted installation: the registration is read as it is at the next start, the database is down, no password. */
    private Cli configured(Cli cli) {
        // the file does not exist yet when the driver is registered: the import is optional
        return cli.withArguments("--ledger.cli.driver.file=" + slashed(file), "--ledger.cli.driver.directory=" + slashed(drivers),
                "--ledger.jdbc.url=" + DOWN, "--spring.config.import=optional:file:" + slashed(file));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8996")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("INS-039 with a registered driver, no stored password and a database that is down, secret-set and token-generate still run and store (a re-run of the installer repairs the installation)")
    void ins039_secretCommandsDoNotNeedTheDatabase(Cli cli) throws Exception {
        Path secrets = root.resolve("secrets");
        ScriptedSecretInput input = new ScriptedSecretInput("the-database-password".toCharArray());

        Outcome password = configured(cli).run(secrets, input, new RecordingOutput(), "secret-set", "ledger.jdbc.password");
        Outcome token = configured(cli).run(secrets, null, new RecordingOutput(), "token-generate", "ledger.mcp.token");

        assertThat(password.exitCode()).isZero();
        assertThat(password.failure()).isNull();
        assertThat(token.exitCode()).isZero();
        assertThat(Files.readString(secrets.resolve("common").resolve("ledger.jdbc.password"))).isEqualTo("the-database-password");
        assertThat(Files.readString(secrets.resolve("mcp").resolve("ledger.mcp.token"))).hasSize(43);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8997")
    @Test
    @DisplayName("INS-039 a command of the ledger (migrate) still needs the database: with it down the run is refused (exit 1), never half done")
    void ins039_aLedgerCommandStillConnects(Cli cli) {
        Outcome result = configured(cli).run(root.resolve("secrets"), null, new RecordingOutput(), "migrate");

        assertThat(result.failure()).as("the application does not start: the database is not reachable").isNotNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8998")
    @Test
    @DisplayName("INS-039 secret, attachment client, test file conversion and upload, MCP check and host preparation commands do not use the local ledger database")
    void ins039_whichCommandsUseTheDatabase() {
        for (CliCommand command : CliCommand.values()) {
            boolean without = command == CliCommand.SECRET_SET || command == CliCommand.TOKEN_GENERATE
                    || command == CliCommand.ATTACHMENTS_PREPARE || command == CliCommand.ATTACHMENTS_SEND
                    || command == CliCommand.ATTACHMENTS_UPLOAD || command == CliCommand.ATTACHMENTS_DOWNLOAD
                    || command == CliCommand.TESTS_CONVERT || command == CliCommand.TESTS_SCAN
                    || command == CliCommand.TESTS_UPLOAD
                    || command == CliCommand.TESTS_STATUS || command == CliCommand.TESTS_SYNC
                    || command == CliCommand.TESTS_MIGRATE
                    || command == CliCommand.MCP_CHECK
                    || command == CliCommand.RENDER_DEPLOY || command == CliCommand.PREPARE_HOST
                    || command == CliCommand.INSTALL_DEFAULT || command == CliCommand.INSTALL
                    || command == CliCommand.HOST_UPDATE;
            assertThat(command.usesDatabase(List.of())).as(command.cliName()).isEqualTo(!without);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9691")
    @Test
    @DisplayName("INS-039 the steps of tests-migrate on the sources run with a database that is down; the steps on the test cases need it")
    void ins039_migrationOfTheSourcesRunsWithoutTheDatabase(Cli cli) throws Exception {
        Path repo = Files.createDirectories(root.resolve("repo"));
        Path source = Files.writeString(repo.resolve("CartTest.java"), """
                import org.junit.jupiter.api.Test;

                class CartTest {
                    @Test void adds() { }
                }
                """);
        Path cases = Files.writeString(root.resolve("cases.json"), """
                {"format":"veridger-migrate-cases","format_version":1,"project_id":"shop",
                 "cases":[{"case_id":"SHOP-TC-UNIT-0001","test_ref":"CartTest.adds()"}]}""");
        Path plan = root.resolve("plan.json");

        assertThat(migrate(cli, "plan", repo.toString(), "--root=" + repo, "--cases=" + cases, "--kind=**=UNIT", "--out=" + plan)
                .exitCode()).isZero();
        assertThat(migrate(cli, "apply", plan.toString(), "--root=" + repo).exitCode()).isZero();
        assertThat(source).content().contains("@VeridgerCase(\"SHOP-TC-UNIT-0001\")");

        Path out = root.resolve("out.json");
        assertThat(migrate(cli, "export", "--project=shop", "--out=" + out).failure()).isNotNull();
        assertThat(migrate(cli, "renumber", root.resolve("request.json").toString(), "--out=" + out).failure()).isNotNull();
        assertThat(out).doesNotExist();
    }

    private Outcome migrate(Cli cli, String... args) {
        return configured(cli).run(root.resolve("secrets"), null, new RecordingOutput(),
                Stream.concat(Stream.of("tests-migrate"), Stream.of(args)).toArray(String[]::new));
    }
}
