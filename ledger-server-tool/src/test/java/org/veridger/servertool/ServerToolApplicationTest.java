// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.CliHelp;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.RecordingOutput;

/** {@code ledger-server-tool} as a program of its own, as far as it answers without starting its application. */
@VeridgerKind("UNIT")
class ServerToolApplicationTest {

    private static final String ENGLISH = "Usage: java -jar ledger-server-tool.jar <command> ";
    private static final String KOREAN = "사용법: java -jar ledger-server-tool.jar <명령> ";

    @AfterEach
    void forgetTheLanguage() {
        LocaleContextHolder.resetLocaleContext();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7930")
    @Test
    @DisplayName("the help names the program and has one line for each command of the server, in both languages")
    void theHelpNamesTheProgram() {
        for (Locale locale : List.of(Locale.ENGLISH, Locale.KOREAN)) {
            LocaleContextHolder.setLocale(locale);
            List<String> answer = new ArrayList<>();

            assertThat(CliHelp.answer(new String[] { "--help" }, ServerToolApplication.program(), answer::add)).isTrue();

            List<String> lines = String.join("\n", answer).lines().toList();
            assertThat(lines.getFirst()).startsWith(locale == Locale.KOREAN ? KOREAN : ENGLISH);
            assertThat(lines).hasSize(ServerCommand.values().length + 1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7931")
    @Test
    @DisplayName("no command, a command of the client and a wrong option of a command that needs no application are refused with exit code 2 and the usage of this program; ledger-cli keeps its own")
    void aRefusalNamesTheProgram() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        for (String[] line : List.of(new String[0], new String[] { "mcp-check" }, new String[] { "install", "--wrong" })) {
            RecordingOutput output = new RecordingOutput();

            assertThat(ServerToolApplication.runProgram(line, output)).isEqualTo(ExitStatus.USAGE.code());

            assertThat(output.info()).isEmpty();
            assertThat(output.warnings()).last().asString().startsWith(ENGLISH);
            if (line.length > 0 && "mcp-check".equals(line[0])) {
                assertThat(output.warnings()).contains("Unknown command.");
            }
        }
        RecordingOutput fromCli = new RecordingOutput();
        assertThat(ServerToolApplication.run(new String[] { "install", "--wrong" }, fromCli)).isEqualTo(ExitStatus.USAGE.code());
        assertThat(fromCli.warnings()).last().asString().startsWith("Usage: java -jar ledger-cli.jar <command> ");
    }
}
