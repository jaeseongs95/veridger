// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.ExitCodeExceptionMapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.commandline.CliFailureAnalyzer;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliRunner;

/**
 * A program that was started with a first command line and stays open: each further line is handed to the
 * runner of the product, as Boot hands it the line of a start, and its failure is mapped to the exit code by the mapper of the
 * product. The beans of a command keep nothing from one line to the next. What a line does not do is start: a line with a Spring
 * property ({@code --ledger...}), with {@code --owner-account} or with {@code --stdin} needs a start of its own and is refused
 * here, and the report of a refusal is not printed ({@link #report} gives its text).
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class OpenCli implements AutoCloseable {

    private static final List<String> OPTIONS_OF_A_START = List.of("owner-account", "stdin");

    private final ConfigurableApplicationContext context;
    private final SwitchedOutput output;
    /** One line at a time: the program has one output. */
    private final ReentrantLock line = new ReentrantLock();

    private static DefaultApplicationArguments requireNoStartOfItsOwn(String... args) {
        DefaultApplicationArguments arguments = new DefaultApplicationArguments(args);
        for (String option : arguments.getOptionNames()) {
            if (option.contains(".") || OPTIONS_OF_A_START.contains(option)) {
                throw new IllegalArgumentException("--" + option + " is read by the start of the program: use Cli.run");
            }
        }
        return arguments;
    }

    /** Runs one more command line; what it prints goes to {@code target}. The outcome has no context: this one stays open. */
    public Outcome run(CliOutput target, String... args) {
        DefaultApplicationArguments arguments = requireNoStartOfItsOwn(args);
        line.lock();
        try {
            output.target = target;
            context.getBean(CliRunner.class).run(arguments);
            return new Outcome(0, null, null);
        } catch (RuntimeException failure) {
            // as in Cli.run: the test asserts on the failure
            return new Outcome(context.getBean(ExitCodeExceptionMapper.class).getExitCode(failure), failure, null);
        } finally {
            line.unlock();
        }
    }

    /** The report that Boot prints for the refusal of a line: its description and, for a usage error, the usage text. */
    public String report(Outcome refused) {
        FailureAnalysis analysis = Objects.requireNonNull(new CliFailureAnalyzer(context.getBeanFactory())
                .analyze(Objects.requireNonNull(refused.failure(), "the line was not refused")), "the failure is no refusal");
        return analysis.getDescription() + "\n" + Objects.requireNonNullElse(analysis.getAction(), "");
    }

    @Override
    public void close() {
        context.close();
    }

    /**
     * Starts the application with a first command line, which has to succeed: what it throws reaches the test.
     *
     * @param setup what the test registers in the application
     */
    public static OpenCli start(SpringApplication application, CliOutput output, Consumer<GenericApplicationContext> setup,
            List<String> settings, String... line) {
        requireNoStartOfItsOwn(line);
        SwitchedOutput switched = new SwitchedOutput(output);
        return new OpenCli(ProgramStart.start(application, switched, setup, settings, line), switched);
    }

    /** The output of an open program: that of the line that runs now. */
    private static final class SwitchedOutput implements CliOutput {

        private volatile CliOutput target;

        private SwitchedOutput(CliOutput first) {
            this.target = first;
        }

        @Override
        public void info(String text) {
            target.info(text);
        }

        @Override
        public void warn(String text) {
            target.warn(text);
        }
    }
}
