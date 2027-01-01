// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.ByteArrayOutputStream;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.CommandOutput;
import org.veridger.files.CommandWords;

/**
 * Entry point of {@code java -jar ledger-client-hook.jar <claude|codex|antigravity>}, {@code ... start}, {@code ... stop} and {@code ... mcp}, and the way
 * of {@code ledger-cli} into this module ({@link #command}): the one class that reads the process (the properties, the environment,
 * the standard streams) and hands the exit code to it.
 * A call to a running resident program loads nothing but {@code java.base}, the classes of this module and those of ledger-files; JNA
 * is loaded only on Windows, when the resident program is started.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Main {

    /** The environment variable that names the key folder: the contract with the installed host configurations and the owner. */
    static final String KEY_DIR_VARIABLE = "LEDGER_HOOK_KEY_DIR";

    /** How an option ends that takes a ticket from the standard input ({@code --upload-ticket-file=-}). */
    private static final String TICKET_FROM_INPUT = "ticket-file=-";

    static void main(String[] arguments) {
        int code = run(arguments);
        // every thread of the client is a daemon, so the process of a call that went well ends here; an exit that is asked for makes
        // the JDK load its logging first
        if (code != 0) {
            System.exit(code);
        }
    }

    private static int run(String[] arguments) {
        try {
            ClientEnvironment environment = environment();
            if (arguments.length == 1 && HookCall.MCP.equals(arguments[0])) {
                CallMemory memory = CallMemory.ofOneLargestCall(CallMemory.DEFAULT_WAIT);
                return new AgentPipe(SharedResident.of(environment), System.out, errors(), memory, Wire.REQUESTS_AT_ONCE)
                        .run(System.in);
            }
            // a host reads UTF-8, a person what the terminal shows
            Console console = ClientCommand.isOfAHost(arguments) ? null : System.console();
            return new ClientCommand(HookClient.of(environment), AgentProgram.of(environment), Wire.MAX_STDIN_BYTES,
                    ClientCommand::processStarted).run(arguments, System.in, CommandOutput.on(System.out, console),
                            CommandOutput.on(System.err, console));
        } catch (IOException | URISyntaxException | IllegalArgumentException unusable) {
            return unavailable(errors(), unusable);
        }
    }

    private static int unavailable(PrintStream err, Exception unusable) {
        err.append("ledger: the hook program is not available: ").append(unusable.getMessage()).append("\n").flush();
        return 2;
    }

    /** Has the resident program run a command line of {@code ledger-cli} that {@link CommandClient#takes} and returns the exit code. */
    public static int command(String[] arguments) {
        PrintStream err = errors();
        try {
            return new CommandClient(environment()).run(request(arguments), CommandOutput.on(System.out, System.console()), err);
        } catch (IOException | URISyntaxException unusable) {
            err.println("ledger: the command could not be carried out: " + unusable.getMessage());
            return 1;
        }
    }

    /**
     * The standard error in the encoding of its reader. A signed call does not ask for it: the JDK loads modules beyond
     * {@code java.base} to look for a terminal, and each call of a host is a new process.
     */
    private static PrintStream errors() {
        return CommandOutput.on(System.err, System.console());
    }

    private static CommandRequest request(String[] arguments) throws IOException {
        // a settings file can use every variable and property of the caller in its placeholders
        Path folder = Path.of("").toAbsolutePath();
        boolean readsFiles = namesSettingsFiles(arguments) || hasSettingsFiles(folder, "config", "*");
        Map<String, String> variables = new LinkedHashMap<>(readsFiles ? System.getenv() : Map.of());
        for (String name : CommandClient.VARIABLES) {
            String value = System.getenv(name);
            if (value != null) {
                variables.put(name, value);
            }
        }
        Map<String, String> properties = new LinkedHashMap<>();
        for (String name : System.getProperties().stringPropertyNames()) {
            if (readsFiles || name.startsWith("ledger.") || name.startsWith("veridger.") || CommandClient.PROPERTIES.contains(name)) {
                properties.put(name, System.getProperty(name));
            }
        }
        boolean ticket = false;
        for (String argument : CommandWords.beforeEndOfOptions(arguments)) {
            ticket |= argument.startsWith("--") && argument.endsWith(TICKET_FROM_INPUT);
        }
        return new CommandRequest(List.of(arguments), folder.toString(), Locale.getDefault().toLanguageTag(),
                variables, properties, ticket ? firstLineOfTheInput() : "");
    }

    /** Whether the caller names the settings files itself: {@code spring.config.*} as an option, a system property or a variable. */
    private static boolean namesSettingsFiles(String[] arguments) {
        for (String argument : CommandWords.beforeEndOfOptions(arguments)) {
            if (argument.startsWith("--" + CommandClient.SETTINGS_FILES)) {
                return true;
            }
        }
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith(CommandClient.SETTINGS_FILES)) {
                return true;
            }
        }
        for (String name : CommandClient.VARIABLES) {
            if (name.startsWith(CommandClient.SETTINGS_FILES_VARIABLE) && System.getenv(name) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a folder, or one that these names lead to from it, holds a settings file that Spring Boot reads without being told: those
     * of the folder itself, of its folder {@code config} and of the folders in that one, for every profile.
     */
    private static boolean hasSettingsFiles(Path folder, String... inner) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "application*.{properties,xml,yaml,yml}")) {
            if (files.iterator().hasNext()) {
                return true;
            }
        } catch (AccessDeniedException _) {
            // Spring Boot opens the files by their names, which the caller may be allowed to do without listing the folder
            return true;
        }
        if (inner.length == 0) {
            return false;
        }
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(folder, inner[0])) {
            for (Path next : folders) {
                if (Files.isDirectory(next) && hasSettingsFiles(next, Arrays.copyOfRange(inner, 1, inner.length))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The first line of the input, with its end, so that a person at a terminal ends it with the Enter key; what is too long is cut. */
    private static String firstLineOfTheInput() throws IOException {
        InputStream in = System.in;
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int next = in.read();
        while (next >= 0 && line.size() <= CommandRequest.MAX_LINE_BYTES) {
            line.write(next);
            next = next == '\n' ? -1 : in.read();
        }
        return line.toString(StandardCharsets.UTF_8);
    }

    static ClientEnvironment environment() throws URISyntaxException {
        // the account is asked for when a program is started (ClientEnvironment.userName)
        return new ClientEnvironment(System.getProperty("user.home"), null,
                System.getenv(KEY_DIR_VARIABLE), currentJava(System.getProperty("java.home")),
                Path.of(System.getProperty("java.io.tmpdir")),
                Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
    }

    static Path currentJava(String javaHome) {
        return ProcessHandle.current().info().command()
                .filter(command -> !command.isBlank())
                .map(Path::of)
                .orElseGet(() -> fallbackJava(javaHome));
    }

    static Path fallbackJava(String javaHome) {
        Path bin = Path.of(javaHome, "bin");
        Path standard = bin.resolve("java");
        return Files.isRegularFile(standard) ? standard : bin.resolve("java.exe");
    }
}
