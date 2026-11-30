// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;
import java.util.Set;

import org.springframework.boot.ApplicationArguments;

/** One command of the tool; the runner finds every implementation as a bean and dispatches by {@link #name()}. */
public interface Command {

    /** The name of the command; the commands of this tool answer a {@link CliCommand}, another program its own {@link CommandName}. */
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
     * @param operands the words after the command name; a refusal is thrown as a {@link CliException}
     * @param arguments the whole command line as Spring Boot parsed it (the options are read from here)
     */
    void run(List<String> operands, ApplicationArguments arguments);
}
