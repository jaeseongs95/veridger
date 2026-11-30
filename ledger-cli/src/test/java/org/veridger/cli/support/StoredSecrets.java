// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The secret store as a test fills it: a secret is a file named by its setting in the folder of its use below the secret directory,
 * which the command line tool imports as a configuration tree (the folders are {@code common}, {@code admin}, {@code mcp} and
 * {@code tool} of {@code SecretFolder}). A test never gives a secret as an option of the command line: the runner refuses it.
 */
public final class StoredSecrets {

    private StoredSecrets() {
    }

    /**
     * Writes the settings file {@code local.yaml} of the operator into this settings folder ({@code ledger.secrets.home}) and
     * returns the file: the command line tool imports it, so a setting that must not be an option (a JDBC URL with a password in it)
     * is given there.
     */
    public static Path settings(Path home, String yaml) {
        try {
            return Files.writeString(Files.createDirectories(home).resolve("local.yaml"), yaml);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Writes the secret {@code name} with this value into {@code folder} of the secret directory and returns the file. */
    public static Path store(Path secretDirectory, String folder, String name, String value) {
        try {
            Path directory = Files.createDirectories(secretDirectory.resolve(folder));
            return Files.writeString(directory.resolve(name), value);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
