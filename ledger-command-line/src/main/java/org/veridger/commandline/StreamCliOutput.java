// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.PrintStream;
import org.springframework.stereotype.Component;
import org.veridger.files.CommandOutput;

/**
 * The only place that touches the process standard streams: the output of every command goes to standard output. It is the answer of
 * the program and no log: it is there before the logging of the application starts and after it ended (the help, a refused command
 * line), and no setting of the logging takes it away from the script that reads it.
 */
@Component
public final class StreamCliOutput implements CliOutput {

    private final PrintStream info;
    private final PrintStream warning;

    public StreamCliOutput() {
        this.info = CommandOutput.on(System.out, System.console());
        this.warning = CommandOutput.on(System.err, System.console());
    }

    @Override
    public void info(String text) {
        info.println(text);
    }

    @Override
    public void warn(String text) {
        warning.println(text);
    }

    /** The answer to a request for help or for the version ({@link CliHelp}), which comes before the application starts. */
    public static void help(String text) {
        CommandOutput.on(System.out, System.console()).println(text);
    }
}
