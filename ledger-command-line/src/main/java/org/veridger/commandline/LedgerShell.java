// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.PrintWriter;
import java.io.Writer;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.shell.core.NonInteractiveShellRunner;
import org.springframework.shell.core.command.CommandExecutionException;
import org.springframework.shell.core.command.CommandRegistry;

/** One command line, run by the runner of Spring Shell: its parser finds the command and its executor runs it. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class LedgerShell {

    /**
     * Runs the command of {@code commands} that the words name; the caller has checked that there is one. What the command throws
     * is thrown as it is, so that a refusal keeps its exit code.
     */
    static void run(CommandRegistry commands, String... words) {
        // no command writes to the writer of the shell: each has the output that its program gave it
        var shell = new NonInteractiveShellRunner(new LedgerCommandParser(commands, words), commands,
                new PrintWriter(Writer.nullWriter()));
        try {
            // the parser holds the words; the runner asks only for some input, and would read one that begins with @ as a file
            shell.run(new String[] { "" });
        } catch (CommandExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw failed;
        } catch (RuntimeException failed) {
            throw failed;
        } catch (Exception undeclared) {
            throw new IllegalStateException(undeclared);
        }
    }
}
