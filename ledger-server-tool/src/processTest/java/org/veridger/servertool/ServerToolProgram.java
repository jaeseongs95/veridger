// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import org.veridger.commandline.StreamCliOutput;

/** The server side as a program of its own, for the tests that start it in a child JVM. */
final class ServerToolProgram {

    private ServerToolProgram() {
    }

    static void main(String[] args) {
        System.exit(ServerToolApplication.run(args, new StreamCliOutput()));
    }
}
