// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.servertool.ServerCommand;
import org.veridger.testing.ChildJvm;
import org.veridger.testing.ChildProcesses;

/**
 * CLH-01 and CLH-02: the main method of {@code ledger-cli}, run in a JVM of its own as {@code java -jar ledger-cli.jar} runs it
 * (what it prints, on which stream, and the exit code). The installation it would read is a folder of the test that does not
 * exist, so no run reads a setting or a secret of this machine. A JVM is started for the help and for one refusal in Korean; what the
 * program does with other lines is asked in this JVM.
 */
@VeridgerKind("CLI")
@ExtendWith(OutputCaptureExtension.class)
class HelpEntryPointTest {

    @TempDir
    Path tmp;

    private record Run(int exit, List<String> out, String err) {
    }

    private Run run(String... args) throws IOException, InterruptedException {
        ProcessBuilder builder = ChildJvm.of(tmp, LedgerCliApplication.class,
                // the code page of the computer is not UTF-8, and the output goes to no terminal, so it is UTF-8 all the same
                List.of("-Duser.language=ko", "-Duser.country=", "-Dstdout.encoding=windows-949", "-Dstderr.encoding=windows-949",
                        "-Dledger.secrets.home=" + tmp.resolve("no-installation")),
                args);
        Path out = Files.createTempFile(tmp, "out", ".txt");
        Path err = Files.createTempFile(tmp, "err", ".txt");
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder.redirectOutput(out.toFile()).redirectError(err.toFile()));
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
            return new Run(process.exitValue(), Files.readAllLines(out, StandardCharsets.UTF_8),
                    Files.readString(err, StandardCharsets.UTF_8));
        }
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
        Run result = run("--help");

        assertThat(result.err()).isEmpty();
        assertThat(result.out()).containsExactlyElementsOf(usage(Bundles.KOREAN.load(), CliCommand.values()));
        assertThat(result.exit()).as(String.join("\n", result.out())).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0179")
    @Test
    @DisplayName("CLH-02 a command line that asks for no help still goes to the application: a word that is no command is refused with exit code 2 and the usage in the report")
    void otherCommandLinesAreUnchanged(CapturedOutput captured) {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            assertThat(LedgerCliApplication.run(new String[] { "no-such-command", "--help" }, new StreamCliOutput()))
                    .isEqualTo(ExitStatus.USAGE.code());
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
        assertThat(captured.getAll()).contains("Unknown command.").contains(Bundles.ENGLISH.load().getProperty("usage.header"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWC01")
    @Test
    @DisplayName("--help after -- is the argument of the command and no request for help: install-default refuses it with exit code 2")
    void helpAfterTheEndOfTheOptionsIsAnArgument() throws Exception {
        Run result = run("install-default", "--", "--help");

        assertThat(result.exit()).as(result.toString()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.out()).isEmpty();
        assertThat(result.err()).contains(Bundles.KOREAN.load().getProperty("error.INVALID_OPTION_VALUE"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1482")
    @Test
    @DisplayName("host-update runs on the commands, messages and exit codes of the tool: a wrong command line is exit 2 with the localized reason and its usage line, a failed step is exit 1 with the report and creates no backup")
    void hostUpdateUsesTheExitCodesAndTheMessagesOfTheTool(CapturedOutput captured) throws Exception {
        Properties korean = Bundles.KOREAN.load();

        Run positional = run("host-update", "backup", tmp.resolve("lib").toString(), tmp.resolve("backup").toString());
        assertThat(positional.exit()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(positional.err()).contains(korean.getProperty("error.TOO_MANY_ARGUMENTS"))
                .contains(korean.getProperty(ServerCommand.HOST_UPDATE.usageKey()));

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            assertThat(LedgerCliApplication.run(new String[] { "host-update", "backup", "--lib=" + tmp.resolve("never-provisioned"),
                    "--backup=" + tmp.resolve("backup") }, new StreamCliOutput())).isEqualTo(ExitStatus.FAILURE.code());
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
        assertThat(captured.getOut()).isEmpty();
        assertThat(captured.getErr()).contains("host-update: Automatic schema migration is not configured");
        assertThat(tmp.resolve("backup")).doesNotExist();
    }
}
