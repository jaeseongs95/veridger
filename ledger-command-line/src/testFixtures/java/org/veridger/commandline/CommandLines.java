// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.PrintWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.shell.core.InputReader;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.CommandRegistry;
import org.veridger.commandline.testing.Calls;

/** What a test hands a command that it runs itself: the context that Spring Shell would make. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CommandLines {

    /** Runs the command with these operands after its name and the options of {@code options}. */
    public static void run(LedgerCommand command, List<String> operands, ApplicationArguments options, CommandCall call) {
        command.run(context(command, operands, options, call), call);
    }

    /** The options of a line, for what reads options only. */
    public static CommandContext options(String... line) {
        LedgerCommand reader = new LedgerCommand() {
            @Override
            public CommandName name() {
                return new CommandName() {
                    @Override
                    public String cliName() {
                        return "read";
                    }

                    @Override
                    public String usageKey() {
                        return "read";
                    }
                };
            }

            @Override
            public void run(CommandContext context, CommandCall call) {
                throw new UnsupportedOperationException("the options are read, nothing runs");
            }
        };
        return context(reader, List.of(), new DefaultApplicationArguments(line), Calls.silent());
    }

    /** The context of a line with the command, the options of {@code options} and these operands, read by the parser. */
    private static CommandContext context(LedgerCommand command, List<String> operands, ApplicationArguments options,
            CommandCall call) {
        List<String> words = new ArrayList<>();
        words.add(command.getName());
        Arrays.stream(options.getSourceArgs()).filter(word -> word.startsWith("--")).forEach(words::add);
        words.add("--");
        words.addAll(operands);
        CommandRegistry registry = new CallRegistry(command, call);
        String line = LedgerCommandParser.line(words.toArray(String[]::new));
        return new CommandContext(new LedgerCommandParser(registry).parse(line), registry,
                new PrintWriter(Writer.nullWriter()), new InputReader() {
                });
    }
}
