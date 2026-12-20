// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A jar that plays {@code ledger-cli.jar} for the hook installers: real Java runs it, so the command that an installer writes
 * ({@code ledger-cli}, {@code ledger-cli.cmd}) runs for real in a real shell. It prints {@code ledger-cli:} and its arguments, one
 * per line between brackets, so that a test sees exactly the arguments that the command passed on.
 */
final class FakeCliJar {

    private static final String SOURCE = """
            public class FakeCli {
                public static void main(String[] args) {
                    System.out.println("ledger-cli:");
                    for (String argument : args) {
                        System.out.println("[" + argument + "]");
                    }
                }
            }
            """;

    private FakeCliJar() {
    }

    /** Writes {@code ledger-cli.jar} into the directory; the fake CLI is compiled once for all the tests ({@link RunnableJars}). */
    static void build(Path directory) throws IOException {
        Files.createDirectories(directory);
        RunnableJars.write(directory.resolve("ledger-cli.jar"), "FakeCli", SOURCE);
    }
}
