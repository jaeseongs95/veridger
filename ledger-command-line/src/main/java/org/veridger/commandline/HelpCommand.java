// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.Command;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.ExitStatus;

/**
 * {@code help [<command>]} of Spring Shell for a program of this tool: the usage lines in the language of the program. The help of
 * Spring Shell itself is in English and has another form.
 */
@RequiredArgsConstructor
final class HelpCommand implements Command {

    static final String NAME = "help";

    private final UnaryOperator<String> messages;
    private final List<? extends CommandName> commands;
    private final Consumer<String> out;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public ExitStatus execute(CommandContext context) {
        List<String> asked = CliOptions.operands(context);
        out.accept(CliHelp.usageText(messages, commands.stream()
                .filter(command -> asked.isEmpty() || asked.contains(command.cliName())).toList()));
        return ExitStatus.OK;
    }
}
