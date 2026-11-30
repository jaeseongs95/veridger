// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.veridger.cli.secret.SecretFolder;

/**
 * Dispatches the first non-option argument to its {@link Command}. An option that is neither a Spring property (a dot in
 * its name), a Boot flag nor declared by the command is refused (UNKNOWN_OPTION), so a mistyped option never passes
 * silently. An option that names a secret of the product ({@link SecretFolder#refusedOnCommandLine}) is refused before any
 * command runs (SECRET_ON_COMMAND_LINE): a secret on the command line is visible in the process list and the shell history, so it
 * enters only through {@code secret-set} and the secret store. A refusal is thrown as a {@link CliException}; Boot maps it to the
 * exit code ({@link CliExitCodeMapper}) and reports it ({@link CliFailureAnalyzer}).
 */
@Component
public class CliRunner implements ApplicationRunner {

    /**
     * The two options of Spring Boot itself that have no dot ({@code --debug}, {@code --trace}); see
     * https://docs.spring.io/spring-boot/reference/features/logging.html (console output).
     */
    private static final Set<String> BOOT_FLAGS = Set.of("debug", "trace");

    private final Map<String, Command> commands = new HashMap<>();

    /**
     * The commands of the program by their word on the command line. Every constant of the enum of command names that the commands
     * are of ({@link CliCommand} here, the enum of the migration tool there) needs its command: one that has none stops the start
     * and names the command.
     */
    CliRunner(List<Command> available) {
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
        List<String> operands = arguments.getNonOptionArgs();
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_COMMAND);
        }
        Command target = Optional.ofNullable(commands.get(operands.getFirst()))
                .orElseThrow(() -> new UsageException(ErrorCode.UNKNOWN_COMMAND));
        CommandName command = target.name();
        try {
            for (String option : arguments.getOptionNames()) {
                if (!option.contains(".") && !BOOT_FLAGS.contains(option) && !target.options().contains(option)) {
                    throw new UsageException(ErrorCode.UNKNOWN_OPTION);
                }
            }
            target.run(operands.subList(1, operands.size()), arguments);
        } catch (UsageException refusal) {
            // from here on the command is known: the report shows its usage line only (no word and an unknown word, above,
            // are the only refusals without a command: there the user has to choose one, so the whole list is shown)
            throw refusal.forCommand(command);
        }
    }

    /**
     * The refusal names the secret and never the value: the value of the option is not read here, and the name that the
     * message shows is the product's own name of the secret, not the text that was typed.
     */
    private static void refuseSecrets(ApplicationArguments arguments) {
        arguments.getOptionNames().stream().map(SecretFolder::refusedOnCommandLine).flatMap(Optional::stream).findFirst()
                .ifPresent(name -> {
                    throw new UsageException(ErrorCode.SECRET_ON_COMMAND_LINE, name);
                });
    }
}
