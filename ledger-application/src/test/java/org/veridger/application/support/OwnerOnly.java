// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.FileModes;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;

/**
 * Folders and files that a test makes itself and then hands to code that refuses what another account can reach (the OAuth key
 * store). Where the file system has POSIX permissions they are owner-only ({@code rwx------}, {@code rw-------}) whatever the umask
 * of the test process gives; where it has ACLs the ACL is settled to the current process account so the code reaches the condition
 * the test is about. The kind of file system decides ({@link FileProtection}, {@link FileModes}), never the name of the operating
 * system.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OwnerOnly {

    /** Makes the folder {@code directory}, whose parent exists, owner-only from its first moment. */
    public static Path directory(Path directory) throws IOException {
        FileProtection protection = protection(directory);
        Files.createDirectory(directory, protection.directoryAttributes());
        protection.settle(directory, false);
        return directory;
    }

    /** Writes {@code text} to {@code file} in UTF-8 and leaves the file owner-only. */
    public static Path file(Path file, String text) throws IOException {
        Files.writeString(file, text, StandardCharsets.UTF_8);
        FileModes.apply(file, FileModes.PRIVATE);
        protection(file).settle(file, false);
        return file;
    }

    private static FileProtection protection(Path path) throws IOException {
        return FileProtection.select(path, fs -> new FileProtection.Acl(ProcessAccount.principal(fs)))
                .orElseGet(FileProtection.Unprotected::new);
    }
}
