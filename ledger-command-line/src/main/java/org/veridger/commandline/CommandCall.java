// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.shell.core.InputReader;
import org.veridger.files.PathGuards;

/**
 * What a command takes from the program that a person or a script has started, besides the words of the command line. A command that
 * can run in another process than that program takes all of it from here and nothing from its own process. It is the input reader
 * of the {@link org.springframework.shell.core.command.CommandContext} of the command, which is how it reaches the command.
 *
 * @param folder    the folder that the program was started in, absolute: a relative path of the command line starts there
 * @param variables the environment variables of the program, for a program that the command starts in turn
 * @param settings  the settings of the program: its environment variables, its files and its secrets
 * @param input     the standard input of the program
 * @param output    where the program shows what the command says
 * @param messages  the texts in the language of the program
 */
public record CommandCall(Path folder, Map<String, String> variables, Environment settings, InputStream input, CliOutput output,
        CliMessages messages) implements InputReader {

    public CommandCall {
        variables = Map.copyOf(variables);
    }

    /** The call of a command that runs in the program itself. */
    public static CommandCall ofThisProcess(ConfigurableEnvironment settings, InputStream input, CliOutput output,
            CliMessages messages) {
        Map<String, String> variables = settings.getSystemEnvironment().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, variable -> variable.getValue().toString()));
        return new CommandCall(Path.of("").toAbsolutePath(), variables, settings, input, output, messages);
    }

    /**
     * The absolute, normalized path that a person gave as {@code raw}.
     *
     * @throws InvalidPathException for a path that {@link PathGuards#userPath(Path, String)} refuses
     */
    public Path path(String raw) {
        return PathGuards.userPath(folder, raw);
    }

    /** How a message names the path that a person gave as {@code raw}: relative when it was given relative. */
    public static String shown(String raw) {
        return Path.of(raw).normalize().toString();
    }

    /** {@link #path(String)}, or a usage error with {@code code}. */
    public Path path(String raw, ErrorKey code) {
        try {
            return path(raw);
        } catch (InvalidPathException refused) {
            throw new UsageException(code, refused, raw);
        }
    }

    /**
     * A file that the command reads: {@link #path(String, ErrorKey)}, and every folder above it an existing plain folder, never a
     * symbolic link or a reparse point ({@link PathGuards#requirePlainDirectories}). The file itself is opened without following
     * links by its reader.
     */
    public Path input(String raw, ErrorKey code) {
        Path path = path(raw, code);
        Path parent = path.getParent();
        if (parent != null) {
            try {
                PathGuards.requirePlainDirectories(parent, true);
            } catch (IOException refused) {
                throw new UsageException(code, refused, raw);
            }
        }
        return path;
    }

    /** The variables and the settings hold secrets. */
    @Override
    public String toString() {
        return "CommandCall[folder=" + folder + "]";
    }
}
