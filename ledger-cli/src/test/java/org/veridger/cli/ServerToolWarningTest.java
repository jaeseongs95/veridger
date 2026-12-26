// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.RecordingOutput;

/** When {@code ledger-cli} says that a command of the server has moved to {@code ledger-server-tool.jar}. */
@VeridgerKind("UNIT")
class ServerToolWarningTest {

    @TempDir
    private Path lib;

    @BeforeEach
    void koreanCaller() {
        LocaleContextHolder.setLocale(Locale.KOREAN);
    }

    @AfterEach
    void forgetTheLanguage() {
        LocaleContextHolder.resetLocaleContext();
    }

    private static List<String> warnings(@Nullable Path jar, CliCommand command, String... more) {
        RecordingOutput output = new RecordingOutput();
        String[] line = new String[more.length + 1];
        line[0] = command.cliName();
        System.arraycopy(more, 0, line, 1, more.length);
        LedgerCliApplication.warnOfServerTool(command, line, jar, output);
        assertThat(output.info()).as("nothing on the standard output").isEmpty();
        return output.warnings();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7926")
    @Test
    @DisplayName("the warning names the command, the releases and the command line that replaces it, in the language of the caller")
    void theWarningNamesTheReplacement() throws IOException {
        Files.createFile(lib.resolve("ledger-server-tool.jar"));

        assertThat(warnings(lib.resolve("ledger-cli.jar"), CliCommand.GRANT, "claude:a")).containsExactly(MessageFormat.format(
                Bundles.KOREAN.load().getProperty("deprecated.moved-cli-command"), "grant", "18.1.0", "19",
                "java -jar ledger-server-tool.jar"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7927")
    @Test
    @DisplayName("no warning where ledger-server-tool.jar does not lie beside the jar, because it would name a program that is not there")
    void noWarningWithoutTheReplacement() throws IOException {
        Files.createDirectory(lib.resolve("ledger-server-tool.jar"));

        assertThat(warnings(lib.resolve("ledger-cli.jar"), CliCommand.GRANT)).as("a folder of that name").isEmpty();
        assertThat(warnings(lib.resolve("other").resolve("ledger-cli.jar"), CliCommand.GRANT)).isEmpty();
        assertThat(warnings(null, CliCommand.GRANT)).as("a program that runs from its classes").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7928")
    @Test
    @DisplayName("no warning for the call of the updater that an older release installed, and none beside the warning that tests-migrate has already")
    void noWarningThatNobodyCanActOn() throws IOException {
        Files.createFile(lib.resolve("ledger-server-tool.jar"));
        Path jar = lib.resolve("ledger-cli.jar");

        assertThat(warnings(jar, CliCommand.HOST_UPDATE, "apply", "--name=veridger")).isEmpty();
        assertThat(warnings(jar, CliCommand.HOST_UPDATE, "plan")).hasSize(1);
        assertThat(warnings(jar, CliCommand.HOST_UPDATE)).hasSize(1);
        assertThat(warnings(jar, CliCommand.TESTS_MIGRATE, "export")).isEmpty();
    }
}
