// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.Set;
import org.springframework.shell.core.command.CommandRegistry;

/**
 * The registry of one execution: the command that runs, and what its program hands it. Spring Shell makes the context of a command
 * itself, and the registry is the part of it that comes from here.
 */
final class CallRegistry extends CommandRegistry {

    private final CommandCall call;

    CallRegistry(LedgerCommand command, CommandCall call) {
        super(Set.of(command));
        this.call = call;
    }

    CommandCall call() {
        return call;
    }
}
