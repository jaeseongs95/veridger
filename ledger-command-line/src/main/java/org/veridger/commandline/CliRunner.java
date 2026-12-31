// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.shell.core.command.CommandOption;
import org.springframework.shell.core.command.CommandRegistry;
import org.springframework.shell.core.command.ParsedInput;
import org.veridger.domain.rule.Deprecations;

/**
 * Dispatches the first operand of a command line to its {@link LedgerCommand} of the {@link CommandRegistry}. An option that is
 * neither a Spring property (a dot in its name), a Boot flag nor declared by the command is refused (UNKNOWN_OPTION), so a mistyped option never passes
 * silently. An option that names a secret of the product ({@link SecretOptions#refusedOnCommandLine}), or whose value is a JDBC URL
 * with a password in it ({@link SecretOptions#carriesPassword}), is refused before any command runs (SECRET_ON_COMMAND_LINE): a secret on the command line is visible in the process list and the shell history, so it
 * enters only through {@code secret-set} and the secret store. A refusal is thrown as a {@link CliException}; Boot maps it to the
 * exit code ({@link CliExitCodeMapper}) and reports it ({@link CliFailureAnalyzer}). A deprecated command or option
 * ({@link Deprecations}, docs/compatibility.md) still runs, after a warning on standard error that names the release that
 * deprecated it, the major version that removes it and its replacement.
 */
public class CliRunner {

    /**
     * The two options of Spring Boot itself that have no dot ({@code --debug}, {@code --trace}); see
     * <a href="https://docs.spring.io/spring-boot/reference/features/logging.html">Spring Boot logging</a> (console output).
     */
    private static final Set<String> BOOT_FLAGS = Set.of("debug", "trace");

    private final CommandRegistry commands;
    private final Deprecations deprecations;

    /**
     * The commands of the program by their word on the command line. Every constant of the enum of command names that the commands
     * are of needs its command: one that has none stops the start and names the command.
     *
     * @param deprecations the commands and options that are warned of
     */
    CliRunner(List<LedgerCommand> available, Deprecations deprecations) {
        this.deprecations = deprecations;
        this.commands = new CommandRegistry(Set.copyOf(available));
        for (LedgerCommand command : available) {
            if (command.name() instanceof Enum<?> name) {
                for (Object known : name.getDeclaringClass().getEnumConstants()) {
                    if (commands.getCommandByName(((CommandName) known).cliName()) == null) {
                        throw new IllegalStateException("No Command bean for " + known);
                    }
                }
            }
        }
    }

    /** Runs the command that this command line names, for the program that the call is of. */
    public void run(String[] words, CommandCall call) {
        ParsedInput input = LedgerCommandParser.read(words);
        refuseSecrets(input);
        String word = LedgerCommandParser.commandWord(words).orElseThrow(() -> new UsageException(ErrorCode.MISSING_COMMAND));
        LedgerCommand target = (LedgerCommand) Optional.ofNullable(commands.getCommandByName(word))
                .orElseThrow(() -> new UsageException(ErrorCode.UNKNOWN_COMMAND));
        dispatch(target, words, input, call, deprecations);
    }

    /**
     * Runs the command that the words name: refuses an option it does not declare, warns of what is deprecated, and has Spring
     * Shell run it. The runner and {@link StandaloneCommand} share it.
     */
    static void dispatch(LedgerCommand target, String[] words, ParsedInput input, CommandCall call, Deprecations deprecations) {
        CommandName command = target.name();
        try {
            for (String option : LedgerCommandParser.optionNames(input)) {
                if (!option.contains(".") && !BOOT_FLAGS.contains(option) && !target.options().contains(option)) {
                    throw new UsageException(ErrorCode.UNKNOWN_OPTION);
                }
            }
            warnDeprecated(command, input, call, deprecations);
            LedgerShell.run(new CallRegistry(target, call), words);
        } catch (UsageException refusal) {
            // from here on the command is known: the report shows its usage line only (no word and an unknown word, above,
            // are the only refusals without a command: there the user has to choose one, so the whole list is shown)
            throw refusal.forCommand(command);
        }
    }

    /** A warning for the command and for each of its options (in the order of their names) that is deprecated. */
    private static void warnDeprecated(CommandName command, ParsedInput input, CommandCall call,
            Deprecations deprecations) {
        CliOutput output = call.output();
        CliMessages messages = call.messages();
        String name = command.cliName();
        deprecations.cliCommand(name).ifPresent(deprecated -> output.warn(messages.get("deprecated.cli-command", name,
                deprecated.since(), Integer.toString(deprecated.removedIn()), deprecated.replacement())));
        LedgerCommandParser.optionNames(input).forEach(option -> deprecations.cliOption(name, option)
                .ifPresent(deprecated -> output.warn(messages.get("deprecated.cli-option", "--" + option, name,
                        deprecated.since(), Integer.toString(deprecated.removedIn()), deprecated.replacement()))));
    }

    /**
     * The refusal names the secret (or the option, for a JDBC URL with a password) and never the value: a value is only looked at
     * here, never kept, and the refusal carries no part of it.
     */
    static void refuseSecrets(ParsedInput input) {
        LedgerCommandParser.optionNames(input).stream().map(option -> refusedOption(input, option)).flatMap(Optional::stream)
                .findFirst().ifPresent(name -> {
                    throw new UsageException(ErrorCode.SECRET_ON_COMMAND_LINE, name);
                });
    }

    /**
     * What the refusal names for an option: the secret that its name stands for, or, for an option of any other name, the option
     * itself when its value is a JDBC URL with the password in it ({@link SecretOptions#carriesPassword}).
     */
    private static Optional<String> refusedOption(ParsedInput input, String option) {
        Optional<String> named = SecretOptions.refusedOnCommandLine(option);
        if (named.isPresent()) {
            return named;
        }
        boolean carries = input.options().stream().filter(given -> option.equals(given.longName()))
                .map(CommandOption::value).filter(Objects::nonNull).anyMatch(SecretOptions::carriesPassword);
        return carries ? Optional.of(option) : Optional.empty();
    }
}
