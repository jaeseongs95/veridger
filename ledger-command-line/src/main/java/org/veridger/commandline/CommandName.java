// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

/**
 * The name of a command of a program that is built on the command line machinery of this module (the runner, the refusals and
 * the usage report). Each program has its own set, an enum that implements this interface.
 */
public interface CommandName extends java.io.Serializable {

    /** The word on the command line. */
    String cliName();

    /** Message key of the command line of this command in the usage text. */
    String usageKey();
}
