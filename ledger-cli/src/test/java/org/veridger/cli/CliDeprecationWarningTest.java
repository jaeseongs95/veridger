// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecation.Kind;
import org.veridger.domain.rule.Deprecations;

/**
 * CMP-21, CMP-22: a deprecated command or option of {@code ledger-cli} still runs after a warning on standard error that names
 * the release that deprecated it, the major version that removes it and its replacement; the deprecations of this release
 * name commands and options that exist.
 */
@VeridgerKind("UNIT")
@ExtendWith(EnglishMessages.class)
class CliDeprecationWarningTest {

    /** A command of a program of its own (not an enum, so the runner asks for no other command). */
    private record Name(String cliName) implements CommandName {

        @Override
        public String usageKey() {
            return "usage.migrate";
        }

        @Override
        public boolean usesDatabase(List<String> operands) {
            return false;
        }
    }

    @RequiredArgsConstructor
    private static final class Recorder implements Command {

        private final List<String> runs = new ArrayList<>();
        private final String word;

        @Override
        public CommandName name() {
            return new Name(word);
        }

        @Override
        public Set<String> options() {
            return Set.of("old-flag", "kept");
        }

        @Override
        public void run(List<String> operands, ApplicationArguments arguments) {
            runs.add(String.join(" ", operands));
        }
    }

    private static CliMessages messages() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new CliMessages(source);
    }

    private static final Deprecations LIST = new Deprecations(List.of(
            new Deprecation(Kind.CLI_COMMAND, "old-command", "15.1.0", "new-command"),
            new Deprecation(Kind.CLI_OPTION, "old-command --old-flag", "15.2.0", "--new-flag"),
            new Deprecation(Kind.CLI_OPTION, "other --kept", "15.2.0", "--x")));

    private static List<String> run(Recorder command, String... args) {
        RecordingOutput output = new RecordingOutput();
        new CliRunner(List.of(command), output, messages(), LIST).run(new DefaultApplicationArguments(args));
        return output.warnings();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6223")
    @Test
    @DisplayName("CMP-21 a deprecated command and its deprecated option warn, each once, and the command runs as before; an option deprecated for another command does not warn")
    void aDeprecatedCommandAndOptionWarnAndRun() {
        Recorder command = new Recorder("old-command");
        List<String> warnings = run(command, "old-command", "a", "--old-flag=1", "--kept=2");

        assertThat(warnings).containsExactly(
                "warning: the command old-command is deprecated since 15.1.0 and will be removed in 16.0.0; use new-command instead.",
                "warning: the option --old-flag of the command old-command is deprecated since 15.2.0 and will be removed in "
                        + "16.0.0; use --new-flag instead.");
        assertThat(command.runs).containsExactly("a");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6224")
    @Test
    @DisplayName("CMP-21 a command that is not deprecated runs without a warning, also with an option of the same name as a deprecated one of another command")
    void anotherCommandDoesNotWarn() {
        Recorder command = new Recorder("other-command");
        assertThat(run(command, "other-command", "--old-flag=1")).isEmpty();
        assertThat(command.runs).containsExactly("");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6225")
    @Test
    @DisplayName("CMP-22 every command and option that this release deprecates is a command and an option of ledger-cli")
    void theDeprecationsOfThisReleaseNameRealCommands() {
        List<String> commands = Arrays.stream(CliCommand.values()).map(CliCommand::cliName).toList();
        for (Deprecation entry : Deprecations.PRODUCT.of(Kind.CLI_COMMAND)) {
            assertThat(commands).contains(entry.name());
        }
        for (Deprecation entry : Deprecations.PRODUCT.of(Kind.CLI_OPTION)) {
            String[] parts = entry.name().split(" --", 2);
            assertThat(commands).contains(parts[0]);
            assertThat(messages().get(CliCommand.values()[commands.indexOf(parts[0])].usageKey())).as("the usage of %s", parts[0])
                    .containsPattern("--" + Pattern.quote(parts[1]) + "(?![a-z0-9-])");
        }
    }
}
