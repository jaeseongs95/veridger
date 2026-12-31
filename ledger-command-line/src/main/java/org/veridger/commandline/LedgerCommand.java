// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import java.util.Set;
import org.springframework.shell.core.command.Command;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.CommandOption;
import org.springframework.shell.core.command.ExitStatus;

/**
 * One command of the tool, a {@link Command} of Spring Shell; the runner finds every implementation as a bean, registers it and
 * dispatches by its name. Spring Shell's parser, executor and runners do not run it: {@link CliRunner} does, on the command line
 * as Spring Boot parsed it, so that a value keeps its blanks and quotes, a refusal is never an exit code of success and no log
 * holds the command line.
 */
public interface LedgerCommand extends Command {

    /** The name of the command, one of the list of its side. */
    CommandName name();

    /**
     * The names of the options of this command ({@code --name=value}, a single word without a dot). Every other option
     * of that form is refused by the runner; an option with a dot in its name is a Spring property and passes, unless it names a secret
     * ({@link CliRunner}: SECRET_ON_COMMAND_LINE).
     */
    default Set<String> options() {
        return Set.of();
    }

    /**
     * @param context the words after the command name and the options of the line ({@link CliOptions} reads them); a refusal is
     *                thrown as a {@link CliException}
     * @param call    what the program that a person or a script started hands the command besides the command line
     */
    void run(CommandContext context, CommandCall call);

    @Override
    default String getName() {
        return name().cliName();
    }

    @Override
    default List<CommandOption> getOptions() {
        return options().stream().sorted().map(option -> CommandOption.with().longName(option).build()).toList();
    }

    /** The input reader of a context of this tool is the call of the command ({@link CliRunner}). */
    @Override
    default ExitStatus execute(CommandContext context) {
        run(context, (CommandCall) context.inputReader());
        return ExitStatus.OK;
    }
}
