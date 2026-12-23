// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;

/**
 * The name of a command of a program that is built on the command line machinery of this module (the runner, the refusals and
 * the usage report). {@link CliCommand} is the set of the commands of {@code ledger-cli}; another program (the migration tool) has
 * a set of its own, an enum that implements this interface, and runs on the same machinery.
 */
public interface CommandName extends java.io.Serializable {

    /** The word on the command line. */
    String cliName();

    /** Message key of the command line of this command in the usage text. */
    String usageKey();

    /** Whether the command works on the ledger database when these are the operands after its name. */
    boolean usesDatabase(List<String> operands);
}
