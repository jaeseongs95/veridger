// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * The kind of the volume a path is on, decided by the attribute views its store supports: never by the name of the operating
 * system (rule ARC-033), and never by the file system as a whole. This module is the only place that asks a store for its views,
 * names a view of a kind of file system or makes the permission attribute of a file, and the structure rule
 * {@code ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly} holds every other module to it: the file protection
 * ({@link FileProtection#select}), the modes of files ({@link FileModes}), the private temporary files and folders
 * ({@link PrivateTemp}), the private folder of a host ({@link PrivateFolder}), and the owner, group and ACL of the folders of a host
 * ({@link PosixAccess}, {@link AclAccess}) take the answer from here, so the question is not put, and not answered differently,
 * anywhere else.
 */
public enum FileKind {

    /** POSIX permissions (a Linux file system): owner, group and mode. */
    POSIX,
    /** ACLs and no POSIX permissions (a Windows file system). */
    ACL,
    /** Neither of the two. */
    OTHER;

    /**
     * The kind of the volume that holds {@code path}, or would hold it: the store of {@code path}, or of its nearest existing ancestor
     * when it does not exist yet. A volume has its own capabilities (a FAT32 or exFAT volume, a network share on a host whose system
     * volume has ACLs), so the kind is never taken from the file system as a whole. A store that cannot be found or read is an
     * error, not a guess, and so is a part of the path that cannot be read: only a part that is not there makes the walk go up, so a
     * folder this account may not look into is never passed over for the volume of a folder above it.
     */
    public static FileKind of(Path path) throws IOException {
        return of(storeOf(path));
    }

    /** The kind of {@code store}: POSIX when the volume supports {@code posix}, else ACL when it supports {@code acl}, else other. */
    public static FileKind of(FileStore store) {
        if (store.supportsFileAttributeView("posix")) {
            return POSIX;
        }
        return store.supportsFileAttributeView("acl") ? ACL : OTHER;
    }

    /** Whether the volume that holds {@code path} has the DOS attribute view (the read-only flag of a file). */
    static boolean hasDosView(Path path) throws IOException {
        return storeOf(path).supportsFileAttributeView("dos");
    }

    /** The store of {@code path} or of its nearest existing ancestor; any failure but absence to read a part is thrown. */
    private static FileStore storeOf(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        for (Path cursor = absolute; cursor != null; cursor = cursor.getParent()) {
            if (exists(cursor)) {
                return Files.getFileStore(cursor);
            }
        }
        throw new NoSuchFileException(absolute.toString(), null, "no part of the path exists, so its volume is not known");
    }

    /** Whether {@code part} is there, read without following a link: false only when it is not, never when it cannot be read. */
    private static boolean exists(Path part) throws IOException {
        try {
            Files.readAttributes(part, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }
}
