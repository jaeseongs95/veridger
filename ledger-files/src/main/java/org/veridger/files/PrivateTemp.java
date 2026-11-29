// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Temporary files and folders that only their owner can use, made with the permissions from their first moment so that they never
 * exist with wider ones: {@code rw-------} (a file) and {@code rwx------} (a folder) where the file system has POSIX permissions
 * ({@link FileModes#creation}), and, where it has not, the protection of the folder they are made in (on a file system with ACLs the
 * ACL that the folder hands down; the caller makes that folder private, see {@link PrivateFolder}). The kind of the file system is
 * decided by {@link FileKind}, never by the name of the operating system (rule ARC-033), and no other module makes the permission
 * attribute of a temporary file or folder itself.
 */
public final class PrivateTemp {

    private PrivateTemp() {
    }

    /** A new empty file in {@code directory}, private to its owner from its first moment. */
    public static Path file(Path directory, String prefix, String suffix) throws IOException {
        return Files.createTempFile(directory, prefix, suffix, FileModes.creation(directory.getFileSystem(), FileModes.PRIVATE));
    }

    /** A new folder in {@code parent}, private to its owner from its first moment. */
    public static Path directory(Path parent, String prefix) throws IOException {
        return Files.createTempDirectory(parent, prefix,
                FileModes.creation(parent.getFileSystem(), FileModes.PRIVATE_DIRECTORY));
    }

    /** A new folder in the default temporary folder of the default file system, private to its owner from its first moment. */
    public static Path directory(String prefix) throws IOException {
        return Files.createTempDirectory(prefix, FileModes.creation(FileSystems.getDefault(), FileModes.PRIVATE_DIRECTORY));
    }
}
