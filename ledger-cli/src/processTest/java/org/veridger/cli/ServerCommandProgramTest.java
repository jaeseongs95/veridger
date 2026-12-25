// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.InstalledCli.Run;

/** The commands of the server with the two built jars that have them, {@code ledger-cli.jar} and {@code ledger-server-tool.jar}. */
@VeridgerKind("CLI")
class ServerCommandProgramTest {

    private static final Path SERVER_TOOL = Path.of(System.getProperty("ledger.test.server-tool-jar"));

    private final Properties korean = Bundles.KOREAN.load();
    @TempDir
    private Path directory;
    private InstalledCli host;

    @BeforeEach
    void host() throws Exception {
        host = InstalledCli.in(directory);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1640")
    @Test
    @DisplayName("ledger-cli.jar alone runs a command of the server: secret-set without a name ends with exit code 2, says what is missing and shows the usage of the command")
    void ledgerCliRunsACommandOfTheServer() throws Exception {
        Run refused = host.run(Map.of(), "secret-set");

        assertThat(refused.exit()).as(refused.toString()).isEqualTo(2);
        assertThat(refused.out()).isEmpty();
        assertThat(refused.err()).contains(korean.getProperty("error.MISSING_ARGUMENT"), korean.getProperty("usage.header"),
                korean.getProperty(CliCommand.SECRET_SET.usageKey()));
        assertThat(String.join("\n", refused.err())).as("no other program is installed").doesNotContain("ledger-server-tool");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1641")
    @Test
    @DisplayName("ledger-server-tool.jar answers the same command with the same output and exit code and no warning; ledger-cli.jar beside it adds one line on the standard error that names it")
    void bothJarsAnswerTheSame() throws Exception {
        Path tool = Files.copy(SERVER_TOOL, directory.resolve("ledger-server-tool.jar"));
        Path cli = Files.copy(InstalledCli.CLI, directory.resolve("ledger-cli.jar"));

        Run fromTool = host.run(tool, Map.of(), "install-default", "instance-name");
        Run fromCli = host.run(cli, Map.of(), "install-default", "instance-name");

        assertThat(fromTool.exit()).as(fromTool.toString()).isZero();
        assertThat(fromTool.out()).hasSize(1);
        assertThat(fromTool.err()).isEmpty();
        assertThat(fromCli.exit()).isZero();
        assertThat(fromCli.out()).isEqualTo(fromTool.out());
        assertThat(fromCli.err()).containsExactly(MessageFormat.format(korean.getProperty("deprecated.moved-cli-command"),
                "install-default", "18.1.0", "19", "java -jar ledger-server-tool.jar"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1642")
    @Test
    @DisplayName("the usage that ledger-server-tool.jar shows names itself, also from the application of a command, and a command of the client is unknown to it")
    void theServerToolNamesItself() throws Exception {
        Run refused = host.run(SERVER_TOOL, Map.of(), "secret-set");
        assertThat(refused.exit()).isEqualTo(2);
        assertThat(refused.err()).contains(korean.getProperty("error.MISSING_ARGUMENT"), korean.getProperty(CliCommand.SECRET_SET.usageKey()))
                .anyMatch(line -> line.contains("java -jar ledger-server-tool.jar <"));
        assertThat(String.join("\n", refused.err())).doesNotContain("ledger-cli.jar <");

        Run client = host.run(SERVER_TOOL, Map.of(), "mcp-check");
        assertThat(client.exit()).isEqualTo(2);
        assertThat(client.err()).first().isEqualTo(korean.getProperty("error.UNKNOWN_COMMAND"));
    }
}
