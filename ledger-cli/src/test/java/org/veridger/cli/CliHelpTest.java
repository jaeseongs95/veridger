// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.CliHelp;
import org.veridger.commandline.CommandName;
import org.veridger.servertool.ServerCommand;

/**
 * CLH-03 to CLH-06: what {@link CliHelp} answers in the process of the test (the answer of the real entry point, in a JVM of
 * its own, is {@code HelpEntryPointTest}).
 */
@VeridgerKind("UNIT")
class CliHelpTest {

    private static final CliHelp.Program PROGRAM = new CliHelp.Program("ledger-cli", null, List.of(CliCommand.values()),
            LedgerCliApplication.program().basenames());

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    /** The lines that {@link CliHelp#answer} gave, or null when it answered nothing. */
    private static @Nullable List<String> answer(CliHelp.Program program, String... args) {
        List<String> printed = new ArrayList<>();
        boolean answered = CliHelp.answer(args, program, printed::add);
        assertThat(answered).as("answered").isEqualTo(!printed.isEmpty());
        return answered ? List.of(String.join("\n", printed).split("\n")) : null;
    }

    private static List<String> usage(Properties messages, CliCommand... commands) {
        List<String> lines = new ArrayList<>(List.of(messages.getProperty("usage.header")));
        for (CliCommand command : commands) {
            lines.add(messages.getProperty(command.usageKey()));
        }
        return lines;
    }

    static Stream<Arguments> everyCommand() {
        return Stream.of(Arguments.of((Object) new String[] { "--help" }), Arguments.of((Object) new String[] { "-h" }),
                Arguments.of((Object) new String[] { "help" }), Arguments.of((Object) new String[] { "--help", "migrate" }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6228")
    @ParameterizedTest(name = "{0}")
    @MethodSource("everyCommand")
    @DisplayName("CLH-03 a help word in front is answered with the header and the line of every command, in the order of the commands, in English")
    void aHelpWordListsEveryCommand(String[] args) {
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        assertThat(answer(PROGRAM, args)).containsExactlyElementsOf(usage(Bundles.ENGLISH.load(), CliCommand.values()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6229")
    @Test
    @DisplayName("CLH-03 the same in Korean: the Korean header and the Korean line of every command")
    void aHelpWordListsEveryCommandInKorean() {
        LocaleContextHolder.setLocale(Locale.KOREAN);

        assertThat(answer(PROGRAM, "--help")).containsExactlyElementsOf(usage(Bundles.KOREAN.load(), CliCommand.values()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6230")
    @Test
    @DisplayName("CLH-04 a command followed by --help is answered with the header and the line of that command only")
    void aCommandWithHelpShowsItsLine() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        Properties english = Bundles.ENGLISH.load();

        assertThat(answer(PROGRAM, "migrate", "--help")).containsExactlyElementsOf(usage(english, CliCommand.MIGRATE));
        assertThat(answer(PROGRAM, "grant", "claude:a", "--help")).containsExactlyElementsOf(usage(english, CliCommand.GRANT));
    }

    static Stream<Arguments> noRequest() {
        return Stream.of(Arguments.of((Object) new String[0]), Arguments.of((Object) new String[] { "migrate" }),
                Arguments.of((Object) new String[] { "no-such-command", "--help" }),
                Arguments.of((Object) new String[] { "--ledger.secrets.home=x", "--help" }),
                Arguments.of((Object) new String[] { "migrate", "--help=yes" }),
                Arguments.of((Object) new String[] { "MIGRATE", "--help" }),
                Arguments.of((Object) new String[] { "--version", "migrate" }),
                Arguments.of((Object) new String[] { "migrate", "--version" }),
                // after "--" a word is an argument
                Arguments.of((Object) new String[] { "attachments-prepare", "--", "--help" }),
                Arguments.of((Object) new String[] { "install-default", "--", "--help" }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6231")
    @ParameterizedTest(name = "{0}")
    @MethodSource("noRequest")
    @DisplayName("CLH-05 any other command line is no request: nothing is printed and the application gets it (a wrong one stays a usage error there)")
    void anyOtherCommandLineIsNoRequest(String[] args) {
        assertThat(answer(PROGRAM, args)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6232")
    @Test
    @DisplayName("CLH-06 --version alone prints the name and the version of the jar, and a text that says the version is unknown when the program does not run from its jar")
    void theVersion() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        assertThat(answer(new CliHelp.Program("ledger-cli", "15.0.0", List.of(CliCommand.values()), PROGRAM.basenames()),
                "--version")).containsExactly("ledger-cli 15.0.0");
        assertThat(answer(PROGRAM, "--version"))
                .containsExactly("ledger-cli (version unknown: not started from its release jar)");
        LocaleContextHolder.setLocale(Locale.KOREAN);
        assertThat(answer(PROGRAM, "--version")).containsExactly("ledger-cli (버전 알 수 없음: 릴리스 jar로 시작하지 않음)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6233")
    @Test
    @DisplayName("CLH-06 the usage text without a command is the general header only, and the program keeps copies of its lists")
    void theTextWithoutACommandAndTheCopies() {
        assertThat(CliHelp.usageText(key -> "<" + key + ">", List.of())).isEqualTo("<usage.header>");
        List<CommandName> commands = new ArrayList<>(List.of(ServerCommand.MIGRATE));
        List<String> basenames = new ArrayList<>(List.of("messages"));
        CliHelp.Program program = new CliHelp.Program("p", null, commands, basenames);
        commands.clear();
        basenames.clear();
        assertThat(program.commands()).isEqualTo(List.of(ServerCommand.MIGRATE));
        assertThat(program.basenames()).containsExactly("messages");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6234")
    @Test
    @DisplayName("CLH-06 the help of ledger-cli reads the bundles of spring.messages.basename of the application and lists every command")
    void theProgramOfTheTool() throws IOException {
        CliHelp.Program program = LedgerCliApplication.program();

        assertThat(program.name()).isEqualTo("ledger-cli");
        assertThat(program.basenames())
                .containsExactlyInAnyOrderElementsOf(basenames(List.of("application-client-tool.properties", "application.properties")));
        assertThat(program.commands()).isEqualTo(List.of(CliCommand.values()));
    }

    /** The bundles that the settings files of these applications name, each once. */
    private static Set<String> basenames(List<String> settings) throws IOException {
        Set<String> names = new HashSet<>();
        for (String file : settings) {
            names.addAll(List.of(PropertiesLoaderUtils.loadProperties(new ClassPathResource(file))
                    .getProperty("spring.messages.basename").split(",")));
        }
        return names;
    }
}
