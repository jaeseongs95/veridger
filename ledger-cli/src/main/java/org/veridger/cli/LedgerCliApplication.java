// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.system.ApplicationHome;
import org.veridger.client.ClientCommands;
import org.veridger.commandline.CliHelp;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.database.time.JvmZone;
import org.veridger.domain.rule.Deprecations;
import org.veridger.hookclient.CommandClient;
import org.veridger.servertool.ServerToolApplication;

/**
 * The command lines of {@code ledger-cli} that the resident program of the PC does not run: the commands
 * of the server ({@link ServerToolApplication}). Of a command line that the resident program runs it only refuses a secret, with the
 * commands of both sides. A request for help or for the version, of any command, is answered before the
 * application starts ({@link CliHelp}), and so is a line without a command of the program.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LedgerCliApplication {

    /** The program that has the commands of the server from the next major version on. */
    private static final String SERVER_TOOL_JAR = "ledger-server-tool.jar";
    /** The command line of the updater of an installed 18.0.0, which no person has written. */
    private static final List<String> UPDATER_CALL = List.of("host-update", "apply");

    static void main(String[] args) {
        JvmZone.pinUtc();
        if (CliHelp.answer(args, program(), StreamCliOutput::help)) {
            return; // nothing has started a thread: the JVM ends with exit code 0
        }
        if (CommandClient.takes(args)) {
            int refused = StandaloneCommand.refuseSecrets(program(), args, new StreamCliOutput());
            if (refused != 0) {
                System.exit(refused);
            }
            return; // the start of the jar has the resident program run it
        }
        System.exit(run(args, new StreamCliOutput()));
    }

    /** Runs the command line and returns the exit code; {@code output} takes what is said before an application has started. */
    static int run(String[] args, CliOutput output) {
        return new DefaultApplicationArguments(args).getNonOptionArgs().stream().findFirst().flatMap(CliCommand::parse)
                .map(command -> {
                    File jar = new ApplicationHome(LedgerCliApplication.class).getSource();
                    warnOfServerTool(command, args, jar == null ? null : jar.toPath(), output);
                    return ServerToolApplication.run(args, output);
                })
                .orElseGet(() -> StandaloneCommand.refuse(program(), args, output));
    }

    /**
     * Says that the command leaves this program, where the program that replaces it lies beside this jar. The one-click update of
     * 18.0.0 installs no {@code ledger-server-tool.jar}, and neither does the installation of a client.
     *
     * @param jar the jar that runs, or null when the program runs from its classes
     */
    static void warnOfServerTool(CliCommand command, String[] args, @Nullable Path jar, CliOutput output) {
        if (jar == null || !Files.isRegularFile(jar.resolveSibling(SERVER_TOOL_JAR), LinkOption.NOFOLLOW_LINKS)
                || List.of(args).subList(0, Math.min(args.length, UPDATER_CALL.size())).equals(UPDATER_CALL)) {
            return;
        }
        Deprecations.PRODUCT.movedCliCommand(command.cliName()).ifPresent(moved -> output.warn(CliMessages.of(program().basenames())
                .get("deprecated.moved-cli-command", moved.name(), moved.since(), Integer.toString(moved.removedIn()),
                        moved.replacement())));
    }

    /** This program for its help: its commands and the base names of the messages of both sides. */
    static CliHelp.Program program() {
        return new CliHelp.Program("ledger-cli", LedgerCliApplication.class.getPackage().getImplementationVersion(),
                List.of(CliCommand.values()),
                Stream.concat(ClientCommands.BASENAMES.stream(), ServerToolApplication.BASENAMES.stream()).distinct().toList());
    }
}
