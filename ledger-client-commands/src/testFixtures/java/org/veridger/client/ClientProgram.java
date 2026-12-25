// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.client.mcp.OAuthCallbacks;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.hookclient.CommandRequest;

/**
 * The commands of the client side as the client program of a PC runs them, for a caller that the test describes. No browser comes
 * back to it, and the PC is connected with no server.
 */
public final class ClientProgram implements OpenCli {

    private final ClientCommands commands;
    private final Caller caller;

    /**
     * What each call brings from the process of its caller.
     *
     * @param folder    the folder that the caller was started in
     * @param variables its environment variables
     * @param settings  the settings of the product among its system properties
     * @param input     the first line of its standard input
     */
    public record Caller(Path folder, Map<String, String> variables, Map<String, String> settings, String input) {

        /** The request of this caller for a command line, in the language of the thread of the test. */
        CommandRequest asks(String... line) {
            return new CommandRequest(List.of(line), folder.toString(), LocaleContextHolder.getLocale().toLanguageTag(), variables,
                    settings, input);
        }
    }

    /** @param setup what the test registers in the application of the commands */
    public ClientProgram(Caller caller, Consumer<GenericApplicationContext> setup) {
        this.caller = caller;
        this.commands = new ClientCommands(new OAuthCallbacks(() -> {
            throw new IllegalStateException("no browser comes back to this program");
        }), _ -> Optional.empty(), setup);
    }

    @Override
    public Outcome run(CliOutput target, String... args) {
        CommandRequest request = caller.asks(args);
        try {
            commands.carryOut(request, target);
            return new Outcome(0, null, null);
        } catch (RuntimeException failure) {
            // the test asserts on the failure
            return new Outcome(commands.report(failure, request, new RecordingOutput()), failure, null);
        }
    }

    /** Runs the command line to its end, with the report of a failure. */
    public int runToTheEnd(CliOutput target, String... args) {
        return commands.run(caller.asks(args), target);
    }

    @Override
    public String report(Outcome refused) {
        RecordingOutput report = new RecordingOutput();
        commands.report(Objects.requireNonNull(refused.failure(), "the line was not refused"), caller.asks(), report);
        return Stream.concat(report.warnings().stream(), Stream.of("")).limit(2).reduce((first, second) -> first + "\n" + second)
                .orElseThrow();
    }

    @Override
    public void close() {
        commands.close();
    }
}
