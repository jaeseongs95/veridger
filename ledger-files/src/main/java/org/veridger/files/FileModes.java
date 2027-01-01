// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.jspecify.annotations.NullUnmarked;

/**
 * The modes of the files of the product, one place for what depends on the kind of the file system ({@link FileKind}): where the
 * file system has POSIX permissions a file is given its mode, where it has not it is left to the protection of the folder it is
 * in (a Windows file system: the ACL it inherits, and the read-only flag for a file that must not be changed). Every inspection and
 * change of an existing file uses {@link LinkOption#NOFOLLOW_LINKS}, save for the one change of {@link #reopen}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FileModes {

    /** A file only its owner can read and write. */
    public static final String PRIVATE = "rw-------";
    /** A folder only its owner can use. */
    public static final String PRIVATE_DIRECTORY = "rwx------";
    /** A file only its owner can read: the form of a file that is finished and never changed again. */
    public static final String PRIVATE_READ_ONLY = "r--------";
    /** A file that its owner and its group can read. */
    public static final String GROUP_READABLE = "rw-r-----";
    /** A file that everybody can read and its owner write (the jars and the settings of an installation). */
    public static final String WORLD_READABLE = "rw-r--r--";
    /** A program that everybody can read and run and its owner write. */
    public static final String WORLD_EXECUTABLE = "rwxr-xr-x";

    /**
     * The attribute that makes a file, a folder or a temporary file or folder {@code mode} from its first moment, so that it never
     * exists with wider permissions; none where the volume that will hold {@code path} has no POSIX permissions ({@link FileKind}).
     * {@code path} is the new file or the folder it is made in.
     */
    public static FileAttribute<?>[] creation(Path path, String mode) throws IOException {
        return FileKind.of(path) == FileKind.POSIX
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode))}
                : new FileAttribute<?>[0];
    }

    /**
     * Gives an existing file {@code mode}; nothing where the file system has no POSIX permissions. The file itself is changed, never
     * what a symbolic link points to ({@link LinkOption#NOFOLLOW_LINKS}: {@code Files.setPosixFilePermissions} follows links).
     */
    public static void apply(Path file, String mode) throws IOException {
        apply(file, PosixFilePermissions.fromString(mode));
    }

    /**
     * Gives an existing file {@code mode}; nothing where the file system has no POSIX permissions. Refuses symbolic links rather
     * than following them to their target.
     */
    public static void apply(Path file, Set<PosixFilePermission> mode) throws IOException {
        if (FileKind.of(file) == FileKind.POSIX) {
            setPermissions(file, mode);
        }
    }

    /**
     * Gives a folder that is the caller's own again {@link #PRIVATE_DIRECTORY}, also where its mode lets nobody in; nothing
     * where the file system has no POSIX permissions. Refuses a link and anything but a folder.
     *
     * <p>Only for a folder in a folder that no other account can change. A change that does not follow links opens the folder
     * first, which the mode of a closed folder refuses to everyone but root, so this one is made by its path. That is safe here
     * alone: nobody else can rename the folder or put a link in its place between the check and the change.
     */
    public static void reopen(Path folder) throws IOException {
        if (FileKind.of(folder) != FileKind.POSIX) {
            return;
        }
        BasicFileAttributes attributes = Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
            throw new FileSystemException(folder.toString(), null, "not a folder of its own");
        }
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString(PRIVATE_DIRECTORY));
    }

    /** Makes the file one that cannot be changed: {@link #PRIVATE_READ_ONLY} where there are modes, else the read-only flag. */
    public static void makeReadOnly(Path file) throws IOException {
        change(file, PRIVATE_READ_ONLY, true);
    }

    /** Makes the file one that can be changed again: {@link #PRIVATE} where there are modes, else the read-only flag cleared. */
    public static void makeWritable(Path file) throws IOException {
        change(file, PRIVATE, false);
    }

    private static void change(Path file, String mode, boolean readOnly) throws IOException {
        if (FileKind.of(file) == FileKind.POSIX) {
            setPermissions(file, PosixFilePermissions.fromString(mode));
        } else if (FileKind.hasDosView(file)) {
            PathGuards.requireNotLink(file);
            DosFileAttributeView dos = findDosView(file);
            if (dos != null) {
                dos.setReadOnly(readOnly);
            }
        }
    }

    private static void setPermissions(Path file, Set<PosixFilePermission> permissions) throws IOException {
        // Keep LinkOption.NOFOLLOW_LINKS so kernel-level O_NOFOLLOW also applies once fixed in the JDK: OpenJDK 25
        // UnixFileAttributeViews$Posix.setMode passes O_NOFOLLOW as the 3rd arg (mode) of open(file, O_RDONLY, O_NOFOLLOW)
        // instead of flags, so open(2) still follows symbolic links before fchmod(2).
        PosixFileAttributeView posix = findPosixView(file);
        if (posix != null) {
            var attributes = posix.readAttributes();
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new FileSystemException(file.toString(), null, "symbolic link or reparse point");
            }
            posix.setPermissions(permissions);
        }
    }

    @NullUnmarked
    private static @Nullable DosFileAttributeView findDosView(Path file) {
        return Files.getFileAttributeView(file, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView findPosixView(Path file) {
        return Files.getFileAttributeView(file, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }
}
