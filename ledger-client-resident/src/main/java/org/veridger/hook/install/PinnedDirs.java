// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;

/**
 * Shared {@link PinnedDirectory} opening helpers that refuse symbolic links and reparse points along every ancestor
 * segment before creating missing directories or touching files inside them.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class PinnedDirs {

    /** Creates missing directories safely after verifying existing ancestors, then opens and pins {@code directory}. */
    static PinnedDirectory openOrCreate(Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Path absolute = directory.toAbsolutePath();
        PathGuards.requirePlainDirectories(absolute, false);
        Files.createDirectories(absolute);
        return PinnedDirectory.open(absolute);
    }

    /** Opens and pins an existing plain directory. */
    static PinnedDirectory openExisting(Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        return PinnedDirectory.open(directory.toAbsolutePath());
    }

    /**
     * Copies the plain file {@code name} of {@code source} to {@code dest}, whose file of that name it replaces in one step by a
     * file that everybody can read, and holds no more than a piece of it in memory. A file larger than {@code maxBytes} is
     * refused. Whatever fails leaves the file in {@code dest} as it was and no new file behind.
     */
    static void copyFile(PinnedDirectory source, PinnedDirectory dest, String name, long maxBytes) throws IOException {
        dest.writeAtomic(name, NewFileMode.WORLD_READABLE, out -> source.copyTo(name, maxBytes, out));
    }

    /**
     * Deletes {@code file} inside its pinned parent directory when present, without creating missing parents and
     * without following links or reparse points.
     */
    static void deleteFileIfExists(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        Path absolute = file.toAbsolutePath();
        Path parent = absolute.getParent();
        Path fileName = absolute.getFileName();
        if (parent == null || fileName == null) {
            throw new IllegalArgumentException("file path must have a parent directory and file name: " + file);
        }
        PathGuards.requirePlainDirectories(parent, false);
        if (Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (PinnedDirectory dir = PinnedDirectory.open(parent)) {
            dir.deleteIfExists(fileName.toString());
        }
    }

    /** Returns the single file name segment of {@code path}, rejecting root-only paths. */
    static String requireFileName(Path path) {
        Path fileName = path.toAbsolutePath().getFileName();
        if (fileName == null) {
            throw new IllegalArgumentException("path must name a file: " + path);
        }
        return fileName.toString();
    }

    /** Returns the parent directory of {@code path}, rejecting root-only paths. */
    static Path requireParent(Path path) {
        Path parent = path.toAbsolutePath().getParent();
        if (parent == null) {
            throw new IllegalArgumentException("path must have a parent directory: " + path);
        }
        return parent;
    }

    /** Rejects NUL and line break characters that could break command lines, unit files, or batch wrappers. */
    static void rejectControlBreaks(String value, String label) {
        Objects.requireNonNull(value, label);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\0' || c == '\r' || c == '\n') {
                throw new IllegalArgumentException(label + " must not contain NUL or line breaks");
            }
        }
    }
}
