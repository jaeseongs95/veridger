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
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The folder of a program of the host that only the accounts it names can reach, for the files with a secret in them. The kind of
 * the file system decides how ({@link FileKind}, never the name of the operating system): where there are POSIX permissions the
 * folder is created {@code rwx------} and refused when group or other can still reach it ({@link FileProtection.Posix}); where there
 * are ACLs the folder is created with the caller's ACL and settled so only the named accounts can reach it ({@link AclAccess}); a
 * file system with neither is refused, as a private file cannot be made on it. Symbolic links, reparse points, and non-directories
 * are always refused, and so is a folder that is there and belongs to another account: its owner can open it again at any time.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PrivateFolder {

    /** The ACL of the folder on a file system with ACLs; asked only there, because the accounts are looked up for it. */
    @FunctionalInterface
    public interface AclEntries {

        List<AclEntry> on(FileSystem fileSystem) throws IOException;
    }

    /**
     * Creates {@code directory} when it is not there and makes it private. Refuses symbolic links, reparse points, existing
     * non-directories, and an existing folder that belongs neither to the account of this process nor, where there are ACLs, to
     * the system or the administrators; nothing of a refused folder is changed. A folder that this call created and that
     * could not be made private is deleted again, so that no later run finds it and takes it for a prepared one; a folder that was there
     * stays.
     *
     * @return what still shows the folder to another account, or empty when the folder is private
     * @throws IOException when the file system has neither POSIX permissions nor ACLs, the path or a folder above it is a link, the
     *         path is a non-directory or a folder of another account, or a change fails
     */
    public static Optional<FileProtection.Exposure> ensure(Path directory, AclEntries acl) throws IOException {
        return ensure(directory, FileKind.of(directory), acl, ProcessAccount.name().orElse(null), null);
    }

    /**
     * As {@link #ensure(Path, AclEntries)} for a file system of the given kind (a test makes each kind of the one it runs on) and
     * the process of {@code account} ({@code null}: not known) on a host with these well-known accounts ({@code null}: the ones of
     * this host, which are asked for only when the folder does not belong to the account).
     */
    static Optional<FileProtection.Exposure> ensure(Path directory, FileKind kind, AclEntries acl, @Nullable String account,
            @Nullable WellKnownAccounts accounts) throws IOException {
        if (kind == FileKind.OTHER) {
            throw new IOException("the file system has neither POSIX permissions nor ACLs");
        }
        PathGuards.requireNoLinkAncestors(directory);
        Optional<BasicFileAttributes> existing = PathGuards.readPlainIfPresent(directory);
        if (existing.isPresent()) {
            if (!existing.orElseThrow().isDirectory()) {
                throw new FileSystemException(directory.toString(), null, "not a directory");
            }
            OwnedPath.requireOwner(directory, account, accounts);
            return settle(directory, kind, acl);
        }
        List<AclEntry> desired = kind == FileKind.ACL ? acl.on(directory.getFileSystem()) : List.of();
        Files.createDirectory(directory, kind == FileKind.ACL
                ? new FileAttribute<?>[] {new FileProtection.AclAttribute(desired)}
                : new FileProtection.Posix().directoryAttributes());
        Optional<FileProtection.Exposure> open;
        try {
            open = settle(directory, kind, _ -> desired);
        } catch (IOException failure) {
            try {
                PinnedDirectory.discard(directory);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        if (open.isPresent()) {
            PinnedDirectory.discard(directory);
        }
        return open;
    }

    /** Makes the existing folder private and says what still shows it to another account. */
    private static Optional<FileProtection.Exposure> settle(Path directory, FileKind kind, AclEntries acl) throws IOException {
        PathGuards.requirePlainDirectory(directory);
        if (kind == FileKind.POSIX) {
            return new FileProtection.Posix().openExposure(directory);
        }
        List<AclEntry> desired = acl.on(directory.getFileSystem());
        AclAccess.set(directory, desired);
        return aclExposure(directory, desired);
    }

    /** The exposure of the ACL of {@code directory}, judged against {@code desired}: no principal may have more than it gives. */
    private static Optional<FileProtection.Exposure> aclExposure(Path directory, List<AclEntry> desired) throws IOException {
        Map<UserPrincipal, Set<AclEntryPermission>> allowedByPrincipal = new HashMap<>();
        for (AclEntry entry : desired) {
            if (entry.type() == AclEntryType.ALLOW) {
                allowedByPrincipal.computeIfAbsent(entry.principal(), ignored -> EnumSet.noneOf(AclEntryPermission.class))
                        .addAll(entry.permissions());
            }
        }
        return FileProtection.exposureOf(AclAccess.read(directory), principal -> allowedByPrincipal.getOrDefault(principal, Set.of()));
    }
}
