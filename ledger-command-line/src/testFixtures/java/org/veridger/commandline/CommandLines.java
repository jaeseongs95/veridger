// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.shell.core.command.CommandContext;
import org.veridger.commandline.testing.Calls;

/** What a test hands a command that it runs itself: the context that the runner of the product would make. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CommandLines {

    /** Runs the command with these operands after its name and the options of {@code options}. */
    public static void run(LedgerCommand command, List<String> operands, ApplicationArguments options, CommandCall call) {
        command.run(CliRunner.context(command, operands, options, call), call);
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
        return CliRunner.context(reader, List.of(), new DefaultApplicationArguments(line), Calls.silent());
    }
}
