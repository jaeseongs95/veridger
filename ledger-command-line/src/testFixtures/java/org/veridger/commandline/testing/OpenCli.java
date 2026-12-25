// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.util.List;
import java.util.function.Consumer;
import org.springframework.boot.SpringApplication;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.commandline.CliOutput;

/** A program that stays open and runs one command line after the other: a start costs far more than most commands. */
public interface OpenCli extends AutoCloseable {

    /** Runs one more command line; what it prints goes to {@code target}. The outcome has no context: this one stays open. */
    Outcome run(CliOutput target, String... args);

    /** The report of the refusal of a line: its description and, for a usage error, the usage text. */
    String report(Outcome refused);

    @Override
    void close();

    /**
     * Starts the application with a first command line, which has to succeed: what it throws reaches the test.
     *
     * @param setup what the test registers in the application
     */
    static OpenCli start(SpringApplication application, CliOutput output, Consumer<GenericApplicationContext> setup,
            List<String> settings, String... line) {
        return OpenApplication.start(application, output, setup, settings, line);
    }
}
