// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.io.PrintStream;
import org.springframework.stereotype.Component;

/** The only place that touches the process standard streams: the output of every command goes to standard output. */
@Component
public final class StreamCliOutput implements CliOutput {

    private final PrintStream info;
    private final PrintStream warning;

    StreamCliOutput() {
        this.info = System.out;
        this.warning = System.err;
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
        System.out.println(text);
    }

    public static void hostUpdatePlan(String text) {
        System.out.println(text);
    }

    public static void hostUpdateFailure(String text) {
        System.err.println(text);
    }
}
