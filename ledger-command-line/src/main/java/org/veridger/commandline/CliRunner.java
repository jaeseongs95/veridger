// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.veridger.domain.rule.Deprecations;

/**
 * Dispatches the first non-option argument to its {@link Command}. An option that is neither a Spring property (a dot in
 * its name), a Boot flag nor declared by the command is refused (UNKNOWN_OPTION), so a mistyped option never passes
 * silently. An option that names a secret of the product ({@link SecretOptions#refusedOnCommandLine}), or whose value is a JDBC URL
 * with a password in it ({@link SecretOptions#carriesPassword}), is refused before any command runs (SECRET_ON_COMMAND_LINE): a secret on the command line is visible in the process list and the shell history, so it
 * enters only through {@code secret-set} and the secret store. A refusal is thrown as a {@link CliException}; Boot maps it to the
 * exit code ({@link CliExitCodeMapper}) and reports it ({@link CliFailureAnalyzer}). A deprecated command or option
 * ({@link Deprecations}, docs/compatibility.md) still runs, after a warning on standard error that names the release that
 * deprecated it, the major version that removes it and its replacement.
 */
@Component
public class CliRunner implements ApplicationRunner {

    /**
     * The two options of Spring Boot itself that have no dot ({@code --debug}, {@code --trace}); see
     * <a href="https://docs.spring.io/spring-boot/reference/features/logging.html">Spring Boot logging</a> (console output).
     */
    private static final Set<String> BOOT_FLAGS = Set.of("debug", "trace");

    private final Map<String, Command> commands = new HashMap<>();
    private final CliOutput output;
    private final CliMessages messages;
    private final Deprecations deprecations;

    /**
     * The commands of the program by their word on the command line. Every constant of the enum of command names that the commands
     * are of needs its command: one that has none stops the start and names the command.
     */
    @Autowired
    CliRunner(List<Command> available, CliOutput output, CliMessages messages) {
        this(available, output, messages, Deprecations.PRODUCT);
    }

    /** The same with another list of deprecations than the one of this release (the tests of the warning). */
    CliRunner(List<Command> available, CliOutput output, CliMessages messages, Deprecations deprecations) {
        this.output = output;
        this.messages = messages;
        this.deprecations = deprecations;
        for (Command command : available) {
            commands.put(command.name().cliName(), command);
        }
        for (Command command : available) {
            if (command.name() instanceof Enum<?> name) {
                for (Object known : name.getDeclaringClass().getEnumConstants()) {
                    if (!commands.containsKey(((CommandName) known).cliName())) {
                        throw new IllegalStateException("No Command bean for " + known);
                    }
                }
            }
        }
    }

    @Override
    public void run(ApplicationArguments arguments) {
        refuseSecrets(arguments);
        String word = commandWord(arguments).orElseThrow(() -> new UsageException(ErrorCode.MISSING_COMMAND));
        Command target = Optional.ofNullable(commands.get(word))
                .orElseThrow(() -> new UsageException(ErrorCode.UNKNOWN_COMMAND));
        dispatch(target, arguments, output, messages, deprecations);
    }

    /** The word of the command line that names the command, if there is one: the first one that is no option. */
    static Optional<String> commandWord(ApplicationArguments arguments) {
        return arguments.getNonOptionArgs().stream().findFirst();
    }

    /**
     * Runs the command that the first operand named: refuses an option it does not declare, warns of what is deprecated, and
     * hands it the operands after its name. The runner and {@link StandaloneCommand} share it.
     */
    static void dispatch(Command target, ApplicationArguments arguments, CliOutput output, CliMessages messages,
            Deprecations deprecations) {
        List<String> operands = arguments.getNonOptionArgs();
        CommandName command = target.name();
        try {
            for (String option : arguments.getOptionNames()) {
                if (!option.contains(".") && !BOOT_FLAGS.contains(option) && !target.options().contains(option)) {
                    throw new UsageException(ErrorCode.UNKNOWN_OPTION);
                }
            }
            warnDeprecated(command, arguments, output, messages, deprecations);
            target.run(operands.subList(1, operands.size()), arguments);
        } catch (UsageException refusal) {
            // from here on the command is known: the report shows its usage line only (no word and an unknown word, above,
            // are the only refusals without a command: there the user has to choose one, so the whole list is shown)
            throw refusal.forCommand(command);
        }
    }

    /** A warning for the command and for each of its options (in the order of their names) that is deprecated. */
    private static void warnDeprecated(CommandName command, ApplicationArguments arguments, CliOutput output,
            CliMessages messages, Deprecations deprecations) {
        String name = command.cliName();
        deprecations.cliCommand(name).ifPresent(deprecated -> output.warn(messages.get("deprecated.cli-command", name,
                deprecated.since(), Integer.toString(deprecated.removedIn()), deprecated.replacement())));
        arguments.getOptionNames().stream().sorted().forEach(option -> deprecations.cliOption(name, option)
                .ifPresent(deprecated -> output.warn(messages.get("deprecated.cli-option", "--" + option, name,
                        deprecated.since(), Integer.toString(deprecated.removedIn()), deprecated.replacement()))));
    }

    /**
     * The refusal names the secret (or the option, for a JDBC URL with a password) and never the value: a value is only looked at
     * here, never kept, and the refusal carries no part of it.
     */
    static void refuseSecrets(ApplicationArguments arguments) {
        arguments.getOptionNames().stream().map(option -> refusedOption(arguments, option)).flatMap(Optional::stream).findFirst()
                .ifPresent(name -> {
                    throw new UsageException(ErrorCode.SECRET_ON_COMMAND_LINE, name);
                });
    }

    /**
     * What the refusal names for an option: the secret that its name stands for, or, for an option of any other name, the option
     * itself when its value is a JDBC URL with the password in it ({@link SecretOptions#carriesPassword}).
     */
    private static Optional<String> refusedOption(ApplicationArguments arguments, String option) {
        Optional<String> named = SecretOptions.refusedOnCommandLine(option);
        if (named.isPresent()) {
            return named;
        }
        List<String> values = Optional.ofNullable(arguments.getOptionValues(option)).orElse(List.of());
        return values.stream().anyMatch(SecretOptions::carriesPassword) ? Optional.of(option) : Optional.empty();
    }
}
