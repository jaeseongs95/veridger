// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.veridger.files.PathGuards;

/**
 * The paths that a person gives a command, read through the one check of {@link PathGuards}: a refused path is a usage error with
 * the error code of the command.
 */
public final class CliPaths {

    private CliPaths() {
    }

    /** The absolute, normalized path of {@code raw} ({@link PathGuards#userPath}), or a usage error with {@code code}. */
    public static Path given(String raw, ErrorCode code) {
        try {
            return PathGuards.userPath(raw).toAbsolutePath();
        } catch (InvalidPathException refused) {
            throw new UsageException(code, refused, String.valueOf(raw));
        }
    }

    /**
     * A file that the command reads: {@link #given}, and every folder above it an existing plain folder, never a symbolic link or
     * a reparse point ({@link PathGuards#requirePlainDirectories}). The file itself is opened without following links by its
     * reader.
     */
    public static Path input(String raw, ErrorCode code) {
        Path path = given(raw, code);
        Path parent = path.getParent();
        if (parent != null) {
            try {
                PathGuards.requirePlainDirectories(parent, true);
            } catch (IOException refused) {
                throw new UsageException(code, refused, String.valueOf(raw));
            }
        }
        return path;
    }
}
