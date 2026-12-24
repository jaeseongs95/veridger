// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.domain.rule.Deprecations;

/**
 * Runs one {@link Command} on the command line machinery of this module without starting the application context: the same
 * parser of the command line ({@link DefaultApplicationArguments}, the one Spring Boot gives a runner), the same refusals of the
 * runner (a secret on the command line, an option the command does not declare, the deprecation warnings), the same bundles
 * ({@link CliMessages#of}) and the same exit codes ({@link CliErrorTranslator}, {@link CliExitCodeMapper}). A refusal is written
 * to the warning stream of the output: its description and, for a usage error, the usage line of the command.
 *
 * <p>Only a command that reads no setting of the application and needs no bean runs here; {@code main} decides which
 * ({@link LedgerCliApplication}).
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
    public static int run(Command command, String[] args, List<String> basenames, CliOutput output) {
        CliMessages messages = CliMessages.of(basenames);
        try {
            ApplicationArguments arguments = new DefaultApplicationArguments(args);
            CliRunner.refuseSecrets(arguments);
            CliRunner.dispatch(command, arguments, output, messages, Deprecations.PRODUCT);
            return ExitStatus.SUCCESS.code();
        } catch (CliException refusal) {
            CliErrorTranslator translator = new CliErrorTranslator(messages, List.of(command.name()));
            CliErrorTranslator.Report report = translator.translate(refusal);
            output.warn(report.description());
            if (report.action() != null) {
                output.warn(report.action());
            }
            return new CliExitCodeMapper(translator).getExitCode(refusal);
        }
    }
}
