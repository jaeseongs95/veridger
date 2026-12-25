// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.veridger.client.mcp.OAuthCallbacks;
import org.veridger.client.mcp.SavedConnection;
import org.veridger.commandline.CliException;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliRunner;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.hookclient.CommandRequest;

/**
 * The commands of the client side ({@link ClientCommand}), which run the command lines of other processes, any number at once. What
 * belongs to one of them is in its {@link CommandCall}; a command keeps nothing from one to the next. They have an application
 * context of their own: the program that holds them reads JSON in another way, has messages of its own, and starts without them.
 */
public final class ClientCommands implements AutoCloseable {

    /** The base names of the messages of the client side ({@code spring.messages.basename}). */
    public static final List<String> BASENAMES = List.of("commandline-messages", "client-messages");

    private static final Set<String> LOG_FLAGS = Set.of("debug", "trace");
    private static final String LOG_SETTINGS = "logging.";

    private final GenericApplicationContext context;

    /**
     * @param callbacks  where the browser of a sign-in comes back to
     * @param connection the server that this PC is connected with
     */
    public ClientCommands(OAuthCallbacks callbacks, SavedConnection connection) {
        this(callbacks, connection, _ -> {
        });
    }

    /** The same with beans that a test registers. */
    ClientCommands(OAuthCallbacks callbacks, SavedConnection connection, Consumer<GenericApplicationContext> setup) {
        AnnotationConfigApplicationContext commands = new AnnotationConfigApplicationContext();
        commands.setClassLoader(ClientCommands.class.getClassLoader());
        try {
            commands.setEnvironment(CallSettings.only(new ResourcePropertySource(new ClassPathResource("client-tool.properties"))));
        } catch (IOException notInTheJar) {
            throw new UncheckedIOException(notInTheJar);
        }
        commands.registerBean(OAuthCallbacks.class, () -> callbacks);
        commands.registerBean(SavedConnection.class, () -> connection);
        setup.accept(commands);
        commands.register(ClientConfiguration.class);
        commands.refresh();
        this.context = commands;
    }

    /**
     * Runs one command line.
     *
     * @param output takes what the command says as it says it, and the reason of a failure
     * @return the exit code ({@link ExitStatus})
     */
    public int run(CommandRequest request, CliOutput output) {
        try {
            carryOut(request, output);
            return ExitStatus.SUCCESS.code();
        } catch (RuntimeException failure) {
            return report(failure, request, output);
        }
    }

    /** Runs one command line; a refusal is thrown as a {@link CliException}. */
    void carryOut(CommandRequest request, CliOutput output) {
        CliMessages messages = messages(request);
        ApplicationArguments arguments = new DefaultApplicationArguments(request.arguments().toArray(String[]::new));
        CommandCall call = new CommandCall(Path.of(request.folder()), request.variables(), CallSettings.of(request),
                new ByteArrayInputStream(request.input().getBytes(StandardCharsets.UTF_8)), output, messages);
        arguments.getOptionNames().stream().filter(option -> LOG_FLAGS.contains(option) || option.startsWith(LOG_SETTINGS)).sorted()
                .forEach(option -> output.warn(messages.get("option.no-effect", "--" + option)));
        context.getBean(CliRunner.class).run(arguments, call);
    }

    /** Tells the caller why the command failed and returns its exit code. What is no refusal is a defect, told with its place. */
    int report(RuntimeException failure, CommandRequest request, CliOutput output) {
        if (failure instanceof CliException refusal) {
            return StandaloneCommand.report(refusal, messages(request), List.of(ClientCommand.values()), output);
        }
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        output.warn(trace.toString());
        return ExitStatus.FAILURE.code();
    }

    private CliMessages messages(CommandRequest request) {
        return context.getBean(CliMessages.class).in(Locale.forLanguageTag(request.language()));
    }

    @Override
    public void close() {
        context.close();
    }
}
