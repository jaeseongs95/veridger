// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.shell.core.command.CommandContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.RecordingOutput;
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
            return "usage.tests-migrate";
        }
    }

    @RequiredArgsConstructor
    private static final class Recorder implements LedgerCommand {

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
        public void run(CommandContext context, CommandCall call) {
            runs.add(String.join(" ", CliOptions.operands(context)));
        }
    }

    private static CliMessages messages() {
        return CliMessages.of(List.of("commandline-messages"));
    }

    private static final Deprecations LIST = new Deprecations(List.of(
            new Deprecation(Kind.CLI_COMMAND, "old-command", "15.1.0", "new-command"),
            new Deprecation(Kind.CLI_OPTION, "old-command --old-flag", "15.2.0", "--new-flag"),
            new Deprecation(Kind.CLI_OPTION, "other --kept", "15.2.0", "--x")));

    private static List<String> run(Recorder command, String... args) {
        RecordingOutput output = new RecordingOutput();
        new CliRunner(List.of(command), LIST).run(new DefaultApplicationArguments(args), Calls.writing(output, messages()));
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
}
