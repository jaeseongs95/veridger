// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildJvm;

/**
 * CLH-01 and CLH-02: the main method of {@code ledger-cli}, run in a JVM of its own as {@code java -jar ledger-cli.jar} runs it
 * (what it prints, on which stream, and the exit code). The installation it would read is a folder of the test that does not
 * exist, so no run reads a setting or a secret of this machine.
 */
@VeridgerKind("CLI")
class HelpEntryPointTest {

    @TempDir
    Path tmp;

    private record Run(int exit, List<String> out, String err) {
    }

    private Run run(String language, String... args) throws IOException, InterruptedException {
        ProcessBuilder builder = ChildJvm.of(tmp, LedgerCliApplication.class,
                List.of("-Duser.language=" + language, "-Duser.country=", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-Dledger.secrets.home=" + tmp.resolve("no-installation")),
                args);
        Path out = Files.createTempFile(tmp, "out", ".txt");
        Path err = Files.createTempFile(tmp, "err", ".txt");
        Process process = builder.redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
        return new Run(process.exitValue(), Files.readAllLines(out, StandardCharsets.UTF_8),
                Files.readString(err, StandardCharsets.UTF_8));
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (var stream = new ClassPathResource(name).getInputStream()) {
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    private static List<String> usage(Properties messages, CliCommand... commands) {
        List<String> lines = new ArrayList<>(List.of(messages.getProperty("usage.header")));
        for (CliCommand command : commands) {
            lines.add(messages.getProperty(command.usageKey()));
        }
        return lines;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1480")
    @Test
    @DisplayName("CLH-01 ledger-cli --help with no installation prints the usage of every command to standard output, nothing to standard error and no report of a failed start, and ends with exit code 0")
    void helpPrintsTheUsageAndEndsWithZero() throws Exception {
        Run result = run("en", "--help");

        assertThat(result.err()).isEmpty();
        assertThat(result.out()).containsExactlyElementsOf(usage(bundle("messages.properties"), CliCommand.values()));
        assertThat(result.exit()).as(String.join("\n", result.out())).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1481")
    @Test
    @DisplayName("CLH-01 ledger-cli --help in a JVM whose language is Korean prints the Korean usage of every command and ends with exit code 0")
    void koreanHelp() throws Exception {
        Run korean = run("ko", "--help");
        assertThat(korean.exit()).isZero();
        assertThat(korean.out()).containsExactlyElementsOf(usage(bundle("messages_ko.properties"), CliCommand.values()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0179")
    @Test
    @DisplayName("CLH-02 a command line that asks for no help still goes to the application: a word that is no command is refused with exit code 2 and the usage in the report")
    void otherCommandLinesAreUnchanged() throws Exception {
        Run unknown = run("en", "no-such-command", "--help");
        assertThat(unknown.exit()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(String.join("\n", unknown.out()) + unknown.err()).contains("Unknown command.")
                .contains(bundle("messages.properties").getProperty("usage.header"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1482")
    @Test
    @DisplayName("host-update runs on the commands, messages and exit codes of the tool: a wrong command line is exit 2 with the localized reason and its usage line, a failed step is exit 1 with the report and creates no backup")
    void hostUpdateUsesTheExitCodesAndTheMessagesOfTheTool() throws Exception {
        Properties korean = bundle("messages_ko.properties");

        Run positional = run("ko", "host-update", "backup", tmp.resolve("lib").toString(), tmp.resolve("backup").toString());
        assertThat(positional.exit()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(positional.err()).contains(korean.getProperty("error.TOO_MANY_ARGUMENTS"))
                .contains(korean.getProperty(CliCommand.HOST_UPDATE.usageKey()));

        Run failed = run("en", "host-update", "backup", "--lib=" + tmp.resolve("never-provisioned"),
                "--backup=" + tmp.resolve("backup"));
        assertThat(failed.exit()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(failed.out()).isEmpty();
        assertThat(failed.err()).contains("host-update: Automatic schema migration is not configured");
        assertThat(tmp.resolve("backup")).doesNotExist();
    }
}
