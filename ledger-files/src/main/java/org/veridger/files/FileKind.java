// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;

/**
 * The kind of file system a process works on, decided by the attribute views the file system supports and never by the name of the
 * operating system (rule ARC-033). This module is the only place that asks {@link FileSystem#supportedFileAttributeViews()}, names a
 * view of a kind of file system or makes the permission attribute of a file, and the structure rule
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

    /** The kind of {@code fileSystem}: POSIX when it has the {@code posix} view, else ACL when it has {@code acl}, else other. */
    public static FileKind of(FileSystem fileSystem) {
        Set<String> views = fileSystem.supportedFileAttributeViews();
        if (views.contains("posix")) {
            return POSIX;
        }
        return views.contains("acl") ? ACL : OTHER;
    }

    /**
     * The kind of the file store backing {@code path}, probed via {@link Files#getFileStore(Path)} so per-volume capabilities
     * (such as a FAT32 or exFAT volume on an ACL-capable host) are reflected accurately. When {@code path} does not exist yet,
     * walks up to the nearest existing ancestor; falls back to {@link #of(FileSystem)} if no ancestor exists or the store cannot
     * be queried.
     */
    public static FileKind of(Path path) {
        for (Path cursor = path.toAbsolutePath(); cursor != null; cursor = cursor.getParent()) {
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    return of(Files.getFileStore(cursor));
                } catch (IOException unavailable) {
                    return of(path.getFileSystem());
                }
            }
        }
        return of(path.getFileSystem());
    }

    /** The kind of {@code store}: POSIX when the volume supports {@code posix}, else ACL when it supports {@code acl}, else other. */
    public static FileKind of(FileStore store) {
        if (store.supportsFileAttributeView("posix")) {
            return POSIX;
        }
        return store.supportsFileAttributeView("acl") ? ACL : OTHER;
    }

    /** Whether {@code fileSystem} has the DOS attribute view (the read-only flag of a file), which a POSIX one is asked about first. */
    static boolean hasDosView(FileSystem fileSystem) {
        return fileSystem.supportedFileAttributeViews().contains("dos");
    }

    /** Whether the file store backing {@code path} has the DOS attribute view, falling back to {@link #hasDosView(FileSystem)}. */
    static boolean hasDosView(Path path) {
        for (Path cursor = path.toAbsolutePath(); cursor != null; cursor = cursor.getParent()) {
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    return Files.getFileStore(cursor).supportsFileAttributeView("dos");
                } catch (IOException unavailable) {
                    return hasDosView(path.getFileSystem());
                }
            }
        }
        return hasDosView(path.getFileSystem());
    }
}
