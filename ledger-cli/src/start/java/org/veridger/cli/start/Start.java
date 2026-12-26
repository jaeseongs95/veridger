// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.start;

import org.veridger.hookclient.CommandClient;
import org.veridger.hookclient.Main;

/**
 * The first class of {@code java -jar ledger-cli.jar}. A command that the resident program of this PC runs goes there without
 * Spring; for every other command line Spring Boot starts the program that is packed around this class.
 */
public final class Start {

    /** The launcher of Spring Boot, which the build puts into the jar; no module has it on its class path. */
    private static final String LAUNCHER = "org.springframework.boot.loader.launch.JarLauncher";

    private Start() {
    }

    static void main(String[] arguments) throws ReflectiveOperationException {
        boolean ofTheClient = CommandClient.takes(arguments);
        if (!ofTheClient || CommandClient.mayHoldSecret(arguments)) {
            // for a command of the client side it ends the process when a secret is on the command line, and returns otherwise
            Class.forName(LAUNCHER).getMethod("main", String[].class).invoke(null, (Object) arguments);
        }
        if (ofTheClient) {
            System.exit(Main.command(arguments));
        }
    }
}
