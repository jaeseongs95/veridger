// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.shell.core.command.ParsedInput;
import org.veridger.client.mcp.OAuthCallbacks;
import org.veridger.client.mcp.SavedConnection;
import org.veridger.commandline.CliException;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliRunner;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.LedgerCommandParser;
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

    /** The setting that holds the port of the loopback address that the browser of a sign-in comes back to. */
    public static final String CALLBACK_PORT = "veridger.client.callback-port";

    private static final Set<String> LOG_FLAGS = Set.of("debug", "trace");
    private static final String LOG_SETTINGS = "logging.";

    private final GenericApplicationContext context;

    /**
     * @param callbackPort the port of the loopback address that the browser of a sign-in comes back to, asked when a sign-in begins
     * @param connection   the server that this PC is connected with
     * @param setup        registers what the program adds to the application of the commands
     */
    public ClientCommands(IntSupplier callbackPort, SavedConnection connection, Consumer<GenericApplicationContext> setup) {
        AnnotationConfigApplicationContext commands = new AnnotationConfigApplicationContext();
        commands.setClassLoader(ClientCommands.class.getClassLoader());
        try {
            ConfigurableEnvironment environment = CallSettings.only(
                    new ResourcePropertySource(new ClassPathResource("application-client-tool.properties")));
            environment.getPropertySources().addLast(port(callbackPort));
            commands.setEnvironment(environment);
        } catch (IOException notInTheJar) {
            throw new UncheckedIOException(notInTheJar);
        }
        commands.registerBean(SavedConnection.class, () -> connection);
        setup.accept(commands);
        commands.register(ClientConfiguration.class);
        commands.refresh();
        this.context = commands;
    }

    /** The sign-ins of the commands that wait for a browser; the program hands them what comes back to {@link OAuthCallbacks#PATH}. */
    public OAuthCallbacks callbacks() {
        return context.getBean(OAuthCallbacks.class);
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
        } catch (CliException refusal) {
            return report(refusal, request, output);
        }
    }

    /** Runs one command line; a refusal is thrown as a {@link CliException}. */
    void carryOut(CommandRequest request, CliOutput output) {
        CliMessages messages = messages(request);
        String[] words = request.arguments().toArray(String[]::new);
        ParsedInput input = LedgerCommandParser.read(words);
        CommandCall call = new CommandCall(Path.of(request.folder()), request.variables(), CallSettings.of(request),
                new ByteArrayInputStream(request.input().getBytes(StandardCharsets.UTF_8)), output, messages);
        LedgerCommandParser.optionNames(input).stream()
                .filter(option -> LOG_FLAGS.contains(option) || option.startsWith(LOG_SETTINGS))
                .forEach(option -> output.warn(messages.get("option.no-effect", "--" + option)));
        if (Boolean.parseBoolean(request.properties().get(HttpConnections.SYSTEM_PROXIES))
                && !Boolean.getBoolean(HttpConnections.SYSTEM_PROXIES)) {
            output.warn(messages.get("option.system-proxies", "-D" + HttpConnections.SYSTEM_PROXIES));
        }
        HttpConnections.during(request, () -> context.getBean(CliRunner.class).run(words, call));
    }

    /** Tells the caller why the command was refused and returns its exit code. */
    int report(CliException refusal, CommandRequest request, CliOutput output) {
        return StandaloneCommand.report(refusal, messages(request), List.of(ClientCommand.values()), output);
    }

    private CliMessages messages(CommandRequest request) {
        return context.getBean(CliMessages.class).in(Locale.forLanguageTag(request.language()));
    }

    private static PropertySource<IntSupplier> port(IntSupplier callbackPort) {
        return new PropertySource<>("program", callbackPort) {
            @Override
            public @Nullable Object getProperty(String name) {
                return CALLBACK_PORT.equals(name) ? getSource().getAsInt() : null;
            }
        };
    }

    @Override
    public void close() {
        context.close();
    }
}
