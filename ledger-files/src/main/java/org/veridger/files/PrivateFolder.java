// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The folder of a program of the host that only the accounts it names can reach, for the files with a secret in them. The kind of
 * the file system decides how ({@link FileKind}, never the name of the operating system): where there are POSIX permissions the
 * folder is created {@code rwx------} and refused when group or other can still reach it ({@link FileProtection.Posix}); where there
 * are ACLs the folder is created with the caller's ACL and settled so only the named accounts can reach it ({@link AclAccess}); a
 * file system with neither is refused, as a private file cannot be made on it. Symbolic links, reparse points, and non-directories
 * are always refused.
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
     * Creates {@code directory} when it is not there and makes it private. Refuses symbolic links, reparse points, and existing
     * non-directories.
     *
     * @return what still shows the folder to another account, or empty when the folder is private
     * @throws IOException when the file system has neither POSIX permissions nor ACLs, the path is a link/non-directory, or a
     *         change fails
     */
    public static Optional<FileProtection.Exposure> ensure(Path directory, AclEntries acl) throws IOException {
        return ensure(directory, FileKind.of(directory.getFileSystem()), acl);
    }

    /** As {@link #ensure(Path, AclEntries)} for a file system of the given kind (a test makes each kind of the one it runs on). */
    static Optional<FileProtection.Exposure> ensure(Path directory, FileKind kind, AclEntries acl) throws IOException {
        if (kind == FileKind.OTHER) {
            throw new IOException("the file system has neither POSIX permissions nor ACLs");
        }
        Optional<BasicFileAttributes> existing = PathGuards.readPlainIfPresent(directory);
        if (existing.isPresent() && !existing.orElseThrow().isDirectory()) {
            throw new FileSystemException(directory.toString(), null, "not a directory");
        }
        FileSystem fileSystem = directory.getFileSystem();
        return switch (kind) {
            case POSIX -> {
                FileProtection posix = new FileProtection.Posix();
                if (existing.isEmpty()) {
                    Files.createDirectory(directory, posix.directoryAttributes());
                }
                PathGuards.requirePlainDirectory(directory);
                yield posix.openExposure(directory);
            }
            case ACL -> {
                List<AclEntry> desired = acl.on(fileSystem);
                if (existing.isEmpty()) {
                    Files.createDirectory(directory, new FileProtection.AclAttribute(desired));
                }
                PathGuards.requirePlainDirectory(directory);
                AclAccess.set(directory, desired);
                yield aclExposure(directory, desired);
            }
            case OTHER -> throw new IOException("the file system has neither POSIX permissions nor ACLs");
        };
    }

    /** Verifies that the effective ACL on {@code directory} is non-empty and grants no access beyond {@code desired}. */
    private static Optional<FileProtection.Exposure> aclExposure(Path directory, List<AclEntry> desired) throws IOException {
        List<AclEntry> actual = AclAccess.read(directory);
        if (actual.isEmpty()) {
            return Optional.of(new FileProtection.Exposure.EmptyAcl());
        }
        Map<UserPrincipal, Set<AclEntryPermission>> allowedByPrincipal = new HashMap<>();
        for (AclEntry entry : desired) {
            if (entry.type() == AclEntryType.ALLOW) {
                allowedByPrincipal.computeIfAbsent(entry.principal(), ignored -> EnumSet.noneOf(AclEntryPermission.class))
                        .addAll(entry.permissions());
            }
        }
        for (AclEntry entry : actual) {
            if (entry.type() != AclEntryType.ALLOW || ServicePrincipalAcl.HARMLESS.containsAll(entry.permissions())) {
                continue;
            }
            Set<AclEntryPermission> permitted = allowedByPrincipal.get(entry.principal());
            if (permitted == null || !permitted.containsAll(entry.permissions())) {
                return Optional.of(new FileProtection.Exposure.AclPrincipal(entry.principal().getName()));
            }
        }
        return Optional.empty();
    }
}
