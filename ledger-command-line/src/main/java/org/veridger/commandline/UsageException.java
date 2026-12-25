// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.Serial;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The command line itself is wrong (exit code 2). Once the command is known, the exception carries it ({@link #command()}),
 * so the report shows the usage line of that command only; before that (no word, or a word that is no command) it has none
 * and the report lists every command.
 */
public final class UsageException extends CliException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final @Nullable CommandName command;

    public UsageException(ErrorKey code, String... arguments) {
        super(code, null, arguments);
        this.command = null;
    }

    public UsageException(ErrorKey code, @Nullable Throwable cause, String... arguments) {
        super(code, cause, arguments);
        this.command = null;
    }

    private UsageException(UsageException refusal, CommandName command) {
        super(refusal.code(), refusal.getCause(), refusal.arguments().toArray(String[]::new));
        this.command = command;
        setStackTrace(refusal.getStackTrace());
    }

    /** The command whose command line was refused; empty when no command was known. */
    public Optional<CommandName> command() {
        return Optional.ofNullable(command);
    }

    /** The same refusal, known to belong to this command. */
    public UsageException forCommand(CommandName refused) {
        return new UsageException(this, refused);
    }
}
