// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ProgramExtension.Program;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.StoredSecrets;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.servertool.support.TestLedgerDatabase;

/**
 * CLI-012: no command prints or logs a secret. The database password and the bearer token are in the secret store, and the
 * password inside a JDBC URL is a setting of the operator's file: a secret is never an option of the command line. The commands
 * run in the ways that print the most (refusals, the debug log of Spring Boot). The captured standard streams, the logs and
 * what the commands printed are then searched for the three secrets.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, ProgramExtension.class })
class OutputSecrecyTest {

    private static final String PASSWORD = "Db-Password-4711-unique";
    private static final String DSN_PASSWORD = "Dsn-Password-0815-unique";
    private static final String TOKEN = "Bearer-Token-0123456789-unique-value";
    private static final List<String> SECRETS = List.of(PASSWORD, DSN_PASSWORD, TOKEN);

    @TempDir
    Path tmp;

    /** Stores the secrets and returns the option that names the installation with them. */
    private String withSecrets() {
        Path secrets = tmp.resolve("secrets");
        StoredSecrets.store(secrets, "common", "ledger.jdbc.password", PASSWORD);
        StoredSecrets.store(secrets, "mcp", "ledger.mcp.token", TOKEN);
        // the URL with a password in it is a setting of the operator's file, not an option: the runner refuses it on the command line
        Path home = tmp.resolve("home");
        StoredSecrets.settings(home, "ledger.jdbc.url: \"jdbc:postgresql://db.example/ledger?user=ledger&password=" + DSN_PASSWORD
                + "\"\n");
        return "--ledger.secrets.home=" + home.toString().replace('\\', '/');
    }

    private static void assertNoSecret(CapturedOutput captured, RecordingOutput output) {
        for (String secret : SECRETS) {
            assertThat(captured.getAll()).as("the log and the streams hold %s", secret).doesNotContain(secret);
            assertThat(output.info()).as("the output holds %s", secret).doesNotContain(secret);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9033")
    @Test
    @DisplayName("CLI-012 a command that is refused (no driver, a usage error, an unreachable MCP server) prints no password, no DSN password and no token, with and without --debug")
    void refusalsAndDebugLogsHoldNoSecret(Program program, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        List<String[]> lines = List.of(new String[] { "migrate" }, new String[] { "grants" }, new String[] { "setup" },
                new String[] { "setup", "--debug" },
                new String[] { "project-add", "only-one-operand" },
                new String[] { "mcp-check", "--url=http://127.0.0.1:1/mcp" },
                new String[] { "mcp-check", "--url=http://127.0.0.1:1/mcp", "--debug" },
                new String[] { "migrate", "--debug" }, new String[] { "driver-register", "--jar=" + tmp.resolve("none.jar"),
                    "--class=" + PostgresDriverJar.DRIVER_CLASS, "--ledger.cli.driver.directory=" + tmp, "--debug" });

        for (String[] line : lines) {
            Outcome result = program.run(tmp.resolve("secrets"), output,
                    Stream.concat(Stream.of(line), Stream.of(withSecrets())).toArray(String[]::new));

            assertThat(result.exitCode()).as(String.join(" ", line)).isNotZero();
        }

        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9034")
    @Test
    @DisplayName("CLI-012 commands that succeed on a database (project-add, grants, codes) print no secret either")
    void successfulCommandsHoldNoSecret(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            for (String[] line : List.of(new String[] { "project-add", "e2e", "E2E", "End-to-end test project" },
                    new String[] { "codes" }, new String[] { "grants" })) {
                Outcome result = cli.withArguments(withSecrets()).withDatabase(database.dataSource()).asProcessUser("alice")
                        .run(tmp.resolve("secrets"), null, output, line);

                assertThat(result.exitCode()).as(String.join(" ", line)).isZero();
            }
        }

        assertNoSecret(captured, output);
    }
}
