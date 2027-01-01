// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.InputStream;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.database.driver.DatabaseVersionFailureAnalyzer;
import org.veridger.database.driver.DriverLoader;
import org.veridger.servertool.ServerToolApplication;
import org.veridger.servertool.secret.ConsoleSecretInput;

/**
 * Runs {@code host-update} the way {@code main} does ({@link StandaloneCommand}), with the standard input and the accounts of
 * the test. What it prints goes to the standard streams, as in the real program, so a test reads it with
 * {@code OutputCaptureExtension}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class HostUpdateRun {

    /** The process streams: standard output for what the command prints, standard error for a refusal. */
    private static final CliOutput STANDARD = new CliOutput() {
        @Override
        public void info(String text) {
            System.out.println(text);
        }

        @Override
        public void warn(String text) {
            System.err.println(text);
        }
    };

    /** The command line {@code host-update <operation> --name=value...}; the arguments are pairs of a name and a value. */
    static String[] line(String operation, Object... namesAndValues) {
        if (namesAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("names and values come in pairs");
        }
        List<String> line = new ArrayList<>(List.of("host-update", operation));
        for (int i = 0; i < namesAndValues.length; i += 2) {
            line.add("--" + namesAndValues[i] + "=" + namesAndValues[i + 1]);
        }
        return line.toArray(String[]::new);
    }

    /** The same line with further words after it (a flag such as {@code --stdin}, or a refused word). */
    static String[] with(String[] line, String... words) {
        List<String> longer = new ArrayList<>(List.of(line));
        longer.addAll(List.of(words));
        return longer.toArray(String[]::new);
    }

    static int run(String... args) {
        return run(InputStream::nullInputStream, args);
    }

    static int run(Supplier<InputStream> standardInput, String... args) {
        return run(standardInput, new SystemHostAccounts(), HostDatabaseUpdate::writePinned, args);
    }

    static int run(Supplier<InputStream> standardInput, HostAccounts accounts, HostDatabaseUpdate.PosixFileWriter posix,
            String... args) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(CliOutput.class, () -> STANDARD);
            context.registerBean(Supplier.class, () -> standardInput);
            context.registerBean(HostAccounts.class, () -> accounts);
            context.registerBean(HostDatabaseUpdate.PosixFileWriter.class, () -> posix);
            context.registerBean(HostUpdateApplier.class, HostUpdateRun::applier);
            context.register(DriverLoader.class, DatabaseVersionFailureAnalyzer.class, HostDatabaseUpdate.class,
                    ConsoleSecretInput.class, HostUpdateCommand.class);
            context.refresh();
            return StandaloneCommand.run(context.getBean(HostUpdateCommand.class), args, ServerToolApplication.BASENAMES,
                    STANDARD);
        }
    }

    static HostDatabaseUpdate database() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(DriverLoader.class,
                DatabaseVersionFailureAnalyzer.class, HostDatabaseUpdate.class)) {
            return context.getBean(HostDatabaseUpdate.class);
        }
    }

    private static SystemHostCommands commands() {
        return new SystemHostCommands(new HostCommandThreads().hostCommandExecutor());
    }

    private static HostUpdateApplier applier() {
        return new HostUpdateConfiguration().hostUpdateApplier(database(), new AttachmentKeyRelocation(), commands(),
                new HostUpdateHealthProbes(), Clock.systemUTC(), new StandardEnvironment());
    }
}
