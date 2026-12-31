// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.domain.rule.Deprecations;

/**
 * Runs one {@link LedgerCommand} on the command line machinery of this module without starting the application context: the same
 * parser of the command line ({@link DefaultApplicationArguments}, the one Spring Boot gives a runner), the same refusals of the
 * runner (a secret on the command line, an option the command does not declare, the deprecation warnings), the same bundles
 * ({@link CliMessages#of}) and the same exit codes ({@link CliErrorTranslator}, {@link CliExitCodeMapper}). A refusal is written
 * to the warning stream of the output: its description and, for a usage error, the usage line of the command.
 *
 * <p>Only a command that reads no setting of the application and needs no bean of it runs here; the program decides which. A command line
 * that names no command of the program is refused here too ({@link #refuse}), with the list of every command.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StandaloneCommand {

    /**
     * @param command the command; the first word of {@code args} is its name
     * @param args the whole command line
     * @param basenames the base names of the bundles of the program, in the order of {@code spring.messages.basename}
     * @param output where the command writes and where a refusal is reported
     * @return the exit code ({@link ExitStatus})
     */
    public static int run(LedgerCommand command, String[] args, List<String> basenames, CliOutput output) {
        CliMessages messages = CliMessages.of(basenames);
        return report(messages, List.of(command.name()), output, () -> {
            ApplicationArguments arguments = new DefaultApplicationArguments(args);
            CliRunner.refuseSecrets(arguments);
            CommandCall call = CommandCall.ofThisProcess(new StandardEnvironment(), StandardInput.ofProcess(), output, messages);
            CliRunner.dispatch(command, arguments, call, Deprecations.PRODUCT);
        });
    }

    /**
     * Refuses a command line whose command the program does not have: a secret on it first, as the runner does, then the missing or
     * the unknown word, with the usage line of every command.
     *
     * @param program the program, whose commands the report lists
     * @param args the whole command line
     * @param output where the refusal is reported
     * @return the exit code ({@link ExitStatus#USAGE})
     */
    public static int refuse(CliHelp.Program program, String[] args, CliOutput output) {
        return report(CliMessages.of(program.basenames()), program.commands(), output, () -> {
            ApplicationArguments arguments = new DefaultApplicationArguments(args);
            CliRunner.refuseSecrets(arguments);
            throw new UsageException(CliRunner.commandWord(arguments).isEmpty() ? ErrorCode.MISSING_COMMAND
                    : ErrorCode.UNKNOWN_COMMAND);
        });
    }

    /**
     * Refuses a command line with a secret on it, with the usage line of every command of the program.
     *
     * @param program the program, whose commands the report lists
     * @param args the whole command line
     * @param output where the refusal is reported
     * @return the exit code ({@link ExitStatus#USAGE}, or {@link ExitStatus#SUCCESS} when no secret is on it)
     */
    public static int refuseSecrets(CliHelp.Program program, String[] args, CliOutput output) {
        return report(CliMessages.of(program.basenames()), program.commands(), output,
                () -> CliRunner.refuseSecrets(new DefaultApplicationArguments(args)));
    }

    /** Runs the work and writes its refusal, if it is refused, to the warning stream of the output. */
    private static int report(CliMessages messages, List<? extends CommandName> commands, CliOutput output, Runnable work) {
        try {
            work.run();
            return ExitStatus.SUCCESS.code();
        } catch (CliException refusal) {
            return report(refusal, messages, commands, output);
        }
    }

    /**
     * Writes a refusal to the warning stream of the output.
     *
     * @param commands the names of the commands of the program, in the order of the usage text
     * @return the exit code of the refusal ({@link ExitStatus})
     */
    public static int report(CliException refusal, CliMessages messages, List<? extends CommandName> commands, CliOutput output) {
        CliErrorTranslator translator = CliErrorTranslator.withoutContext(messages, commands);
        CliErrorTranslator.Report report = translator.translate(refusal);
        output.warn(report.description());
        if (report.action() != null) {
            output.warn(report.action());
        }
        return CliExitCodeMapper.over(translator).getExitCode(refusal);
    }
}
