// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ExitCodeEvent;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.StandardInput;

/**
 * Starts the real application of a side the way its {@code run} does. Only what a test registers ({@code setup}) and the output can be
 * swapped. The exit code is the one Boot publishes as an {@link ExitCodeEvent} after {@code CliExitCodeMapper} mapped the failure, or
 * the code of {@link SpringApplication#exit} when the run succeeded; the failure report itself is what Boot logs
 * ({@code CliFailureAnalyzer}), which a test reads with {@code OutputCaptureExtension}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProgramStart {

    /**
     * Runs one command line in an application of its own.
     *
     * @param output null keeps the product stream output
     * @param setup what the test registers in the application
     * @param settings the options that the test adds behind the line
     */
    public static Outcome run(SpringApplication application, @Nullable CliOutput output,
            Consumer<GenericApplicationContext> setup, List<String> settings, String... line) {
        AtomicReference<@Nullable ConfigurableApplicationContext> started = new AtomicReference<>();
        ExitCodes exitCodes = new ExitCodes();
        application.addListeners(exitCodes);
        try {
            ConfigurableApplicationContext context = start(application, output, setup.andThen(started::set), settings, line);
            return new Outcome(SpringApplication.exit(context), null, context);
        } catch (RuntimeException failure) {
            // The test entry plays the boundary of the program (what main() does): whatever the start throws is handed to the
            // test in the Outcome, which asserts on it. Nothing is swallowed.
            return new Outcome(exitCodes.code.get(), failure, started.get());
        }
    }

    static ConfigurableApplicationContext start(SpringApplication application, @Nullable CliOutput output,
            Consumer<GenericApplicationContext> setup, List<String> settings, String... line) {
        application.addInitializers(context -> {
            GenericApplicationContext generic = (GenericApplicationContext) context;
            if (output != null) {
                generic.registerBean("testCliOutput", CliOutput.class, () -> output, bean -> bean.setPrimary(true));
            }
            setup.accept(generic);
        });
        return application.run(Stream.concat(Stream.of(line), settings.stream()).toArray(String[]::new));
    }

    /** Lets the environment contain these simulated environment variables without passing them on the command line. */
    public static Consumer<GenericApplicationContext> environment(Map<String, String> variables) {
        return context -> context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("testEnvironment", new LinkedHashMap<>(variables)));
    }

    /** Lets the program read this stream as its standard input: one stream for the whole run, as that of a process is. */
    public static Consumer<GenericApplicationContext> standardInput(InputStream shared) {
        return context -> context.registerBean("testStandardInput", StandardInput.class, () -> new StandardInput() {
            @Override
            public InputStream stream() {
                return shared;
            }
        }, bean -> bean.setPrimary(true));
    }

    /** Lets the program run as if it had been started in {@code folder}. */
    public static Consumer<GenericApplicationContext> folder(Path folder) {
        return context -> context.registerBean("testCall", CommandCall.class, () -> {
            CommandCall own = context.getBean("ownCall", CommandCall.class);
            return new CommandCall(folder, own.variables(), own.settings(), own.input(), own.output(), own.messages());
        }, bean -> bean.setPrimary(true));
    }

    /** The secrets directory of an open program none of whose lines reads or stores a secret: a name that no folder has. */
    public static Path folderNeverMade() {
        return Path.of(System.getProperty("java.io.tmpdir"), "open-cli-" + UUID.randomUUID());
    }

    private static final class ExitCodes implements ApplicationListener<ExitCodeEvent> {

        private final AtomicInteger code = new AtomicInteger();

        @Override
        public void onApplicationEvent(ExitCodeEvent event) {
            code.set(event.getExitCode());
        }
    }
}
