// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.client.ClientApplication;
import org.veridger.commandline.CliHelp;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.database.time.JvmZone;
import org.veridger.servertool.ServerToolApplication;

/**
 * The command line program {@code ledger-cli}: it looks at the command and hands the command line to the side that has it, the
 * commands of the client ({@link ClientApplication}) or the ones of the server ({@link ServerToolApplication}). A request for help or
 * for the version is answered before either starts ({@link CliHelp}), and so is a line without a command of the program.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LedgerCliApplication {

    static void main(String[] args) {
        JvmZone.pinUtc();
        if (CliHelp.answer(args, program(), StreamCliOutput::help)) {
            return; // nothing has started a thread: the JVM ends with exit code 0
        }
        System.exit(run(args, new StreamCliOutput()));
    }

    /** Runs the command line and returns the exit code; {@code output} takes what is said before an application has started. */
    private static int run(String[] args, CliOutput output) {
        return Side.of(args).map(side -> switch (side) {
            case CLIENT -> ClientApplication.run(args);
            case SERVER -> ServerToolApplication.run(args, output);
        }).orElseGet(() -> StandaloneCommand.refuse(program(), args, output));
    }

    /** This program for its help: its commands and the base names of the messages of both sides. */
    static CliHelp.Program program() {
        return new CliHelp.Program("ledger-cli", LedgerCliApplication.class.getPackage().getImplementationVersion(),
                List.of(CliCommand.values()),
                Stream.concat(ClientApplication.BASENAMES.stream(), ServerToolApplication.BASENAMES.stream()).distinct().toList());
    }
}
