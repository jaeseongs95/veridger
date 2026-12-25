// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresOwnerOnlyStorage;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.servertool.support.ScriptedSecretInput;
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
    @DisplayName("INS-039 the secret and host preparation commands do not use the local ledger database (the commands of the client side have none: the architecture rules of ledger-cli)")
    void ins039_whichCommandsUseTheDatabase() {
        Set<ServerCommand> without = Set.of(ServerCommand.SECRET_SET, ServerCommand.TOKEN_GENERATE, ServerCommand.RENDER_DEPLOY,
                ServerCommand.PREPARE_HOST, ServerCommand.INSTALL_DEFAULT, ServerCommand.INSTALL, ServerCommand.HOST_UPDATE);
        for (ServerCommand command : ServerCommand.values()) {
            assertThat(command.usesDatabase()).as(command.cliName()).isEqualTo(!without.contains(command));
        }
    }
}
