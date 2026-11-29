// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.util.List;
import java.util.Optional;

/**
 * The folder of a program of the host that only the accounts it names can reach, for the files with a secret in them. The kind of
 * the file system decides how ({@link FileKind}, never the name of the operating system): where there are POSIX permissions the
 * folder is created {@code rwx------} and refused when group or other can still reach it ({@link FileProtection.Posix}); where there
 * are ACLs the ACL that the caller names replaces what the folder inherited ({@link AclAccess}); a file system with neither is
 * refused, as a private file cannot be made on it.
 */
public final class PrivateFolder {

    /** The ACL of the folder on a file system with ACLs; asked only there, because the accounts are looked up for it. */
    @FunctionalInterface
    public interface AclEntries {

        List<AclEntry> on(FileSystem fileSystem) throws IOException;
    }

    private PrivateFolder() {
    }

    /**
     * Creates {@code directory} when it is not there and makes it private. The caller refuses a symbolic link before it calls this.
     *
     * @return what still shows the folder to another account (an existing POSIX folder that group or other can reach), empty when
     *         the folder is private
     * @throws IOException when the file system has neither POSIX permissions nor ACLs, or a change fails
     */
    public static Optional<FileProtection.Exposure> ensure(Path directory, AclEntries acl) throws IOException {
        return ensure(directory, FileKind.of(directory.getFileSystem()), acl);
    }

    /** As {@link #ensure(Path, AclEntries)} for a file system of the given kind (a test makes each kind of the one it runs on). */
    static Optional<FileProtection.Exposure> ensure(Path directory, FileKind kind, AclEntries acl) throws IOException {
        FileSystem fileSystem = directory.getFileSystem();
        return switch (kind) {
            case POSIX -> {
                FileProtection posix = new FileProtection.Posix();
                if (!Files.exists(directory)) {
                    Files.createDirectory(directory, posix.directoryAttributes());
                }
                yield posix.openExposure(directory);
            }
            case ACL -> {
                if (!Files.exists(directory)) {
                    Files.createDirectory(directory);
                }
                AclAccess.set(directory, acl.on(fileSystem));
                yield Optional.empty();
            }
            case OTHER -> throw new IOException("the file system has neither POSIX permissions nor ACLs");
        };
    }
}
