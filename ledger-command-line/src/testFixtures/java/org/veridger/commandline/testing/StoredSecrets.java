// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The secret store as a test fills it: a secret is a file named by its setting in the folder of its use below the secret directory,
 * which the command line tool imports as a configuration tree (the folders are {@code common}, {@code admin} and {@code mcp} of
 * the server side). A test never gives a secret as an option of the command line: the runner refuses it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StoredSecrets {

    /**
     * Writes the settings file {@code local.yaml} of the operator into this settings folder ({@code ledger.secrets.home}).
     * The command line tool imports it, so a setting that must not be an option (a JDBC URL with a password in it)
     * is given there.
     */
    public static void settings(Path home, String yaml) {
        try {
            Files.writeString(Files.createDirectories(home).resolve("local.yaml"), yaml);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Writes the secret {@code name} with this value into {@code folder} of the secret directory. */
    public static void store(Path secretDirectory, String folder, String name, String value) {
        try {
            Path directory = Files.createDirectories(secretDirectory.resolve(folder));
            Files.writeString(directory.resolve(name), value);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
