// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.shell.core.NonInteractiveShellRunner;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.DefaultCommandParser;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.Calls;
import org.veridger.domain.rule.Deprecations;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** A command line that Spring Shell parses and runs: what reaches the command, what comes back and what is logged. */
@VeridgerKind("UNIT")
class LedgerShellTest {

    private enum Name implements CommandName {
        KEEP;

        @Override
        public String cliName() {
            return "keep";
        }

        @Override
        public String usageKey() {
            return "keep";
        }
    }

    private static final class Keeping implements LedgerCommand {

        private final List<String> operands = new ArrayList<>();
        private final List<String> notes = new ArrayList<>();
        private RuntimeException refusal;

        @Override
        public CommandName name() {
            return Name.KEEP;
        }

        @Override
        public Set<String> options() {
            return Set.of("note");
        }

        @Override
        public void run(CommandContext context, CommandCall call) {
            if (refusal != null) {
                throw refusal;
            }
            operands.addAll(CliOptions.operands(context));
            notes.addAll(CliOptions.values(context, "note"));
        }
    }

    /** What a shell that joins or splits a line, or unquotes a value, would change. */
    private static final List<String> HARD_WORDS = List.of("two  blanks", " around ", "C:\\new folder\\", "\\\\host\\share",
            "\"quoted\"", "'quoted'", "\\\"", "it's", "say \"hi\"", "a=b=--c", "", "-h", "-x", "@file", "line\nbreak\ttab");

    private static void run(Keeping command, String... words) {
        new CliRunner(List.of(command), Deprecations.PRODUCT).run(words, Calls.silent());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWP01")
    @Test
    @DisplayName("an operand and an option value reach the command exactly as the program got them")
    void everyWordReachesTheCommandAsItWasGiven() {
        for (String word : HARD_WORDS) {
            Keeping command = new Keeping();

            run(command, "keep", word, "--note=" + word);

            assertThat(command.operands).containsExactly(word);
            assertThat(command.notes).containsExactly(word);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWP04")
    @Test
    @DisplayName("a word with a null character, which a caller of the resident program can send, is refused and not read as two words")
    void aWordIsNeverReadAsTwo() {
        Keeping command = new Keeping();

        assertThatThrownBy(() -> run(command, "keep", "value-only-here\0--note=x"))
                .isInstanceOfSatisfying(UsageException.class,
                        refusal -> assertThat(refusal.code()).isEqualTo(ErrorCode.INVALID_ENCODING))
                .hasMessageNotContaining("only-here");
        assertThat(command.operands).isEmpty();
        assertThat(command.notes).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWP02")
    @Test
    @DisplayName("what a command throws comes back as it was thrown, so that it keeps its exit code")
    void theFailureOfACommandIsNotWrapped() {
        Keeping command = new Keeping();
        command.refusal = new IllegalStateException("the command fails");

        assertThatThrownBy(() -> run(command, "keep")).isSameAs(command.refusal);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWP03")
    @Test
    @DisplayName("no logger writes a value of the command line, also when the user turns every logger up by its name")
    void noLoggerWritesAValueOfTheLine() {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        List<Logger> raised = List.of(root, (Logger) LoggerFactory.getLogger(DefaultCommandParser.class),
                (Logger) LoggerFactory.getLogger(NonInteractiveShellRunner.class));
        List<Level> before = raised.stream().map(Logger::getLevel).toList();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        root.addAppender(log);
        try {
            raised.forEach(logger -> logger.setLevel(Level.TRACE));

            run(new Keeping(), "keep", "operand-only-here", "--note=value-only-here");

            assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(message -> message.contains("only-here"));
        } finally {
            root.detachAppender(log);
            for (int index = 0; index < raised.size(); index++) {
                raised.get(index).setLevel(before.get(index));
            }
        }
    }
}
