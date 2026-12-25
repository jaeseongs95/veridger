// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;
import java.util.Optional;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.commandline.migration.MigrationStep;

/** The side of the product that runs a command line. */
enum Side {
    CLIENT,
    SERVER;

    /** The side that has the command of this line, or none when it names no command of the program. */
    static Optional<Side> of(String... args) {
        List<String> operands = new DefaultApplicationArguments(args).getNonOptionArgs();
        return operands.stream().findFirst().flatMap(CliCommand::parse).map(command -> {
            boolean client = command == CliCommand.TESTS_MIGRATE ? !migratesOnTheServer(operands) : command.ofClient();
            return client ? CLIENT : SERVER;
        });
    }

    /** Whether the step that follows {@code tests-migrate} works on the ledger database. */
    private static boolean migratesOnTheServer(List<String> operands) {
        return operands.stream().skip(1).findFirst().flatMap(MigrationStep::parse).filter(MigrationStep::usesDatabase).isPresent();
    }
}
