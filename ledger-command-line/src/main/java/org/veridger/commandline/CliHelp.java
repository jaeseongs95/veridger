// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandRegistry;
import org.veridger.files.CommandWords;

/**
 * The answer to a command line that asks for help or for the version, given by the main method before the application starts:
 * {@code --help}, {@code -h} or {@code help} as the first word lists every command, a command followed by {@code --help} shows
 * the line of that command, and {@code --version} alone prints the name and the version of the program. The answer goes to
 * standard output with exit code 0: it reads no setting, no secret and no database, and it is no refusal. Every other command
 * line goes to the application as before, so a wrong one is still a usage error (exit 2) with the usage text in its report
 * ({@link CliErrorTranslator}).
 *
 * <p>The texts are the ones of the application: the same bundles (the base names of {@code spring.messages.basename}), read as
 * Spring Boot reads them (UTF-8, no fallback to the locale of the machine) in the locale that {@link CliMessages} uses (the
 * locale of the JVM when none is set).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CliHelp {

    /** The words that ask for the list of every command when they come first. */
    private static final Set<String> HELP_WORDS = Set.of("--help", "-h", "help");

    /** The option that asks for the line of the command that comes first. */
    private static final String HELP_OPTION = "--help";

    /** The one word that asks for the version. */
    private static final String VERSION_OPTION = "--version";

    /**
     * A program built on the command line machinery of this module.
     *
     * @param name the name of the program, as its jar is named
     * @param version the version of its jar ({@code Implementation-Version}), or null when it does not run from its jar
     * @param commands its commands, in the order of the usage text
     * @param basenames the base names of its bundles, in the order of {@code spring.messages.basename}
     */
    public record Program(String name, @Nullable String version, List<? extends CommandName> commands, List<String> basenames) {

        public Program {
            commands = List.copyOf(commands);
            basenames = List.copyOf(basenames);
        }
    }

    /**
     * The commands whose usage a command line asks for: every command for a help word in front, the one command for a command
     * with {@code --help} after it, and nothing for any other command line (it is no request for help).
     */
    static Optional<List<CommandName>> requested(String[] args, List<? extends CommandName> commands) {
        if (args.length == 0) {
            return Optional.empty();
        }
        if (HELP_WORDS.contains(args[0])) {
            return Optional.of(List.copyOf(commands));
        }
        if (!CommandWords.beforeEndOfOptions(args).contains(HELP_OPTION)) {
            return Optional.empty();
        }
        return commands.stream().filter(command -> Objects.equals(command.cliName(), args[0])).findFirst().map(List::of);
    }

    /**
     * Prints what the command line asks for and returns true; returns false, and prints nothing, for a command line that asks
     * for neither help nor the version.
     */
    public static boolean answer(String[] args, Program program, Consumer<String> out) {
        boolean version = args.length == 1 && VERSION_OPTION.equals(args[0]);
        Optional<List<CommandName>> shown = requested(args, program.commands());
        if (!version && shown.isEmpty()) {
            return false;
        }
        CliMessages bundle = CliMessages.of(program.basenames());
        UnaryOperator<String> messages = bundle::get;
        if (version) {
            out.accept(program.name() + " " + Optional.ofNullable(program.version()).orElseGet(() -> messages.apply("version.unknown")));
        } else {
            CommandRegistry help = new CommandRegistry(Set.of(new HelpCommand(messages, program.commands(), out)));
            List<CommandName> asked = shown.orElseThrow();
            LedgerShell.run(help, asked.size() == 1
                    ? new String[] { HelpCommand.NAME, asked.getFirst().cliName() } : new String[] { HelpCommand.NAME });
        }
        return true;
    }

    /** The usage text of these commands: the header, then the line of each command in the given order. */
    public static String usageText(UnaryOperator<String> messages, List<? extends CommandName> shown) {
        List<String> lines = new ArrayList<>();
        lines.add(messages.apply("usage.header"));
        for (CommandName command : shown) {
            lines.add(messages.apply(command.usageKey()));
        }
        return String.join("\n", lines);
    }
}
