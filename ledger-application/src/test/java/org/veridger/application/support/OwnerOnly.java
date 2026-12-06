// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.veridger.files.FileModes;

/**
 * Folders and files that a test makes itself and then hands to code that refuses what another account can reach (the OAuth key
 * store). Where the file system has POSIX permissions they are owner-only ({@code rwx------}, {@code rw-------}) whatever the umask
 * of the test process gives, so the code reaches the condition the test is about; where it has ACLs nothing changes, as the code
 * sets the ACL itself. The kind of file system decides ({@link FileModes}), never the name of the operating system.
 */
public final class OwnerOnly {

    private OwnerOnly() {
    }

    /** Makes the folder {@code directory}, whose parent exists, owner-only from its first moment. */
    public static Path directory(Path directory) throws IOException {
        return Files.createDirectory(directory,
                FileModes.creation(directory.getFileSystem(), FileModes.PRIVATE_DIRECTORY));
    }

    /** Writes {@code text} to {@code file} in UTF-8 and leaves the file owner-only. */
    public static Path file(Path file, String text) throws IOException {
        Files.writeString(file, text, StandardCharsets.UTF_8);
        FileModes.apply(file, FileModes.PRIVATE);
        return file;
    }
}
