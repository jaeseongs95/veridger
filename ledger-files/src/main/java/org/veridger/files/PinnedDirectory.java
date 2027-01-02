// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * A directory handle pinned against path-swap, symbolic-link, and reparse-point replacement while operations execute
 * inside it.
 *
 * <p>Selection is purely capability-based: when {@link Files#newDirectoryStream(Path)} returns a
 * {@link SecureDirectoryStream}, operations are executed relative to that directory descriptor with
 * {@link java.nio.file.LinkOption#NOFOLLOW_LINKS}. Otherwise, the handle falls back to the package-private Win32
 * {@code kernel32} boundary ({@link WindowsPinnedDirectory}), which keeps a directory handle open without
 * {@code FILE_SHARE_DELETE} and opens every child with {@code FILE_FLAG_OPEN_REPARSE_POINT}. Hosts offering neither
 * capability throw {@link UnsupportedOperationException} rather than silently downgrading to path-based operations.
 *
 * <p>The Win32 boundary also refuses a file that has another name (a hard link) wherever a file is read, moved, replaced,
 * deleted or asked for with {@link #isRegularFile}. A {@link SecureDirectoryStream} does not tell how many names a file has.
 *
 * <p>Every method accepting a child name requires a single safe path segment: blank names, {@code .}, {@code ..},
 * separators ({@code /}, {@code \}), colons, NUL and control characters, characters that change the direction of text,
 * trailing dots or spaces, and reserved device names are rejected with {@link InvalidPathException}.
 */
public sealed interface PinnedDirectory extends AutoCloseable
        permits SecureDirectoryStreamPinnedDirectory, WindowsPinnedDirectory {

    /**
     * Opens and pins an existing plain directory. Rejects {@code null}, missing paths, non-directories, and any
     * symbolic link or reparse point at {@code directory} or among its ancestors.
     *
     * @throws UnsupportedOperationException when the host supports neither {@link SecureDirectoryStream} nor Win32
     *     {@code kernel32} handle pinning
     */
    static PinnedDirectory open(@Nullable Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        if (directory.toString().indexOf('\0') >= 0) {
            throw new InvalidPathException(directory.toString(), "Nul character not allowed");
        }
        Path absolute = directory.toAbsolutePath();
        PathGuards.requirePlainDirectories(absolute, true);
        BasicFileAttributes before = PathGuards.requirePlainDirectory(absolute);

        DirectoryStream<Path> stream = Files.newDirectoryStream(absolute);
        if (stream instanceof SecureDirectoryStream<Path> secure) {
            return SecureDirectoryStreamPinnedDirectory.create(absolute, before, secure);
        }
        stream.close();
        if (!WindowsPinnedDirectory.isSupported()) {
            throw new UnsupportedOperationException(
                    "PinnedDirectory requires SecureDirectoryStream or Win32 kernel32 handle pinning");
        }
        return WindowsPinnedDirectory.open(absolute);
    }

    /**
     * Whether the ACL of {@code directory} takes nothing from the folders above; false on a host without such ACLs and for a
     * folder of another provider. A symbolic link or reparse point at {@code directory} is refused.
     */
    static boolean keepsOutInherited(Path directory) throws IOException {
        if (!Objects.equals(directory.getFileSystem(), FileSystems.getDefault())) {
            return false;
        }
        PathGuards.requireNotLink(directory);
        return WindowsPinnedDirectory.isSupported() && WindowsPinnedDirectory.keepsOutInherited(directory.toAbsolutePath());
    }

    /**
     * On a host with ACLs: the folder takes no entry from the folders above from now on, and keeps the entries it has. The JDK
     * writes an ACL without that mark ({@link AclAccess#set} calls this after it does). Only the file system of the host hands
     * entries down, so a folder of another provider is left alone. A symbolic link or reparse point at {@code directory} is
     * refused.
     *
     * @throws java.nio.file.AccessDeniedException when this account may not change the ACL of the folder
     */
    static void keepOutInherited(Path directory) throws IOException {
        if (!Objects.equals(directory.getFileSystem(), FileSystems.getDefault())) {
            return;
        }
        PathGuards.requireNotLink(directory);
        if (WindowsPinnedDirectory.isSupported()) {
            WindowsPinnedDirectory.keepOutInherited(directory.toAbsolutePath());
        }
    }

    /**
     * Deletes the file or the empty folder at {@code path}, which the caller has made and gives up, if it is still there. It is
     * deleted in the folder of the path only, which is pinned for it: a link or a junction that has taken the place of that folder,
     * or of one above it, is refused, and an entry of the same name behind it stays. A caller whose folder may be reached through a
     * link names it by its real path, read before the file is made ({@link #real}).
     *
     * <p>Where nothing can be pinned (another file system than the one of the host, or a host without the capability) the folders are
     * looked at right before the entry is deleted by its path.
     */
    static void discard(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        if (!Objects.equals(absolute.getFileSystem(), FileSystems.getDefault())) {
            discardByPath(absolute);
            return;
        }
        try (PinnedDirectory folder = open(absolute.getParent())) {
            folder.deleteIfExists(absolute.getFileName().toString());
        } catch (UnsupportedOperationException nothingToPinWith) {
            discardByPath(absolute);
        }
    }

    private static void discardByPath(Path path) throws IOException {
        PathGuards.requireNoLinkAncestors(path);
        Files.deleteIfExists(path);
    }

    /** {@code path} below the real path of its folder, which goes through no link; the entry itself need not be there. */
    static Path real(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        Path folder = absolute.getParent();
        return folder == null ? absolute : folder.toRealPath().resolve(absolute.getFileName());
    }

    /**
     * What tells the file at {@code file}, which has {@code attributes}, from every other file: the key of the file system, or
     * where it gives none (Windows) the volume and the index of the file, read without following a link. {@code null} when the
     * host tells neither.
     */
    static @Nullable Object fileKey(Path file, BasicFileAttributes attributes) throws IOException {
        Object key = attributes.fileKey();
        return key == null && WindowsPinnedDirectory.isSupported() ? WindowsPinnedDirectory.fileKey(file) : key;
    }

    /**
     * Returns the absolute path passed when this handle was opened (or resolved from its parent for
     * {@link #openDirectory(String)}).
     */
    Path path();

    /**
     * Opens and pins a direct plain subdirectory of this directory, refusing links, reparse points, and non-directories.
     */
    PinnedDirectory openDirectory(String name) throws IOException;

    /**
     * Copies the bytes of a direct plain regular file inside this directory to {@code out} through one handle that stays open to
     * the end of the file, without following links or reparse points and without holding the file in memory. A file larger than
     * {@code maxBytes} is refused, at the latest when the byte after that many is read: what {@code out} got before a failure is
     * a part of a file and has to be thrown away. A failure of {@code out} is passed on as it is, and {@code out} is not closed.
     */
    void copyTo(String name, long maxBytes, OutputStream out) throws IOException;

    /**
     * Reads all bytes of a direct plain regular file inside this directory without following links or reparse points,
     * rejecting files larger than {@code maxBytes} (or than an array can be). For small files: a large one goes through
     * {@link #copyTo}.
     */
    default byte[] readAllBytes(String name, long maxBytes) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        copyTo(name, Math.min(maxBytes, Integer.MAX_VALUE - 8), content);
        return content.toByteArray();
    }

    /**
     * Writes {@code content} to a unique temporary file created exclusively inside this directory, flushes it, and replaces
     * {@code name} by it atomically within this directory. The file stays open from its creation until it has the name, and it
     * takes the name only if it is still the file that was written: Windows renames it by that handle; elsewhere its entry has to
     * be the same file before and after the rename. Refuses what {@code file} does not allow to be replaced
     * ({@link NewFile.Existing}), before or after {@code content} is written. A name that has to be free is looked at right before
     * the rename; Windows also renames without the right to replace, elsewhere a file that comes in between is replaced.
     *
     * <p>{@code content} is not held in memory. When it fails, for example because it finds that what it copied is not what it
     * should be, its failure is passed on, the temporary file is deleted and {@code name} stays as it was. A file that took the
     * name of the temporary file meanwhile is left where it is; where the host deletes by name only, a file that takes that name
     * in the very moment of the deletion cannot be told apart.
     */
    void writeAtomic(String name, NewFile file, Content content) throws IOException;

    /** As {@link #writeAtomic(String, NewFile, Content)}, for a file with {@code mode} that replaces a plain file. */
    default void writeAtomic(String name, NewFileMode mode, Content content) throws IOException {
        writeAtomic(name, NewFile.of(mode), content);
    }

    /** As {@link #writeAtomic(String, NewFileMode, Content)}, for a small content and a file that is private to its owner. */
    default void writeAtomic(String name, byte[] content) throws IOException {
        requireChildName(name);
        Objects.requireNonNull(content, "content");
        writeAtomic(name, NewFileMode.PRIVATE, out -> out.write(content));
    }

    /** Writes the content of a new file, piece by piece; the stream ends with this call. */
    @FunctionalInterface
    interface Content {
        void writeTo(OutputStream out) throws IOException;
    }

    /** Who may read a new file where the file system has POSIX permissions; elsewhere the file inherits those of the directory. */
    @RequiredArgsConstructor
    @Getter(AccessLevel.PACKAGE)
    enum NewFileMode {
        /** Its owner alone. */
        PRIVATE(FileModes.PRIVATE, false),
        /** Everybody, whatever the umask of the process is. For a directory into which only trusted accounts write. */
        WORLD_READABLE(FileModes.WORLD_READABLE, true),
        /** As {@link #WORLD_READABLE}, for a program: everybody may run it as well. */
        WORLD_EXECUTABLE(FileModes.WORLD_EXECUTABLE, true),
        /** Its owner and, for reading, its group, whatever the umask of the process is. */
        GROUP_READABLE(FileModes.GROUP_READABLE, true),
        /**
         * Everybody whom the umask of the process does not exclude. The file is given its mode when it is created and never
         * after that, so this is the one for a directory into which another account writes too.
         */
        WORLD_READABLE_AS_MASKED(FileModes.WORLD_READABLE, false);

        private final String permissions;
        /** Whether the file is given the permissions once more, because the umask may have taken some of them. */
        private final boolean exact;
    }

    /**
     * Atomically moves a plain regular file {@code sourceName} to {@code targetName} within this directory, replacing a plain
     * file of that name and refusing symbolic links, reparse points, and directories as either source or existing target.
     */
    default void moveWithin(String sourceName, String targetName) throws IOException {
        moveWithin(sourceName, targetName, NewFile.Existing.PLAIN_FILE);
    }

    /** As {@link #moveWithin(String, String)}, in the place of what {@code existing} allows. */
    void moveWithin(String sourceName, String targetName, NewFile.Existing existing) throws IOException;

    /**
     * Deletes a direct plain file or empty plain directory inside this directory if it exists, refusing symbolic links
     * and reparse points without deleting or following them.
     */
    void deleteIfExists(String name) throws IOException;

    /**
     * Returns {@code true} only when {@code name} exists as a direct regular file that is neither a symbolic link nor a
     * reparse point. A regular file refused for a second name is a {@link FileSystemException}, not {@code false}: it is there.
     */
    boolean isRegularFile(String name) throws IOException;

    /**
     * Returns {@code true} only when {@code name} exists as a direct directory that is neither a symbolic link nor a
     * reparse point.
     */
    boolean isDirectory(String name) throws IOException;

    /** Returns the sorted direct entry names in this directory without following links. */
    List<String> listNames() throws IOException;

    /**
     * Re-verifies that {@link #path()} still resolves without links to the same pinned directory identity (file key or
     * volume serial plus file index and final path). Throws {@link FileSystemException} if a swap or link is detected.
     */
    void verifyUnchanged() throws IOException;

    /** Releases the underlying handle; calling this method more than once has no effect. */
    @Override
    void close() throws IOException;

    /** The name of a new temporary file. It starts with two dots: a folder of secrets is read as settings but for such names. */
    static String newTemporaryName() {
        return "..pinned-" + UUID.randomUUID() + ".tmp";
    }

    /**
     * Validates that {@code name} is a single safe child segment inside a pinned directory and returns {@code name}.
     */
    static String requireChildName(@Nullable String name) {
        if (name == null || name.isBlank()) {
            throw new InvalidPathException(String.valueOf(name), "blank child name");
        }
        if (".".equals(name) || "..".equals(name)) {
            throw new InvalidPathException(name, "relative navigation segment is forbidden");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c < 0x20 || c == 0x7F) {
                throw new InvalidPathException(name, "invalid character in child name");
            }
        }
        if (PathGuards.hasDirectionControl(name)) {
            throw new InvalidPathException(name, "text direction control in child name");
        }
        char last = name.charAt(name.length() - 1);
        if (last == '.' || last == ' ') {
            throw new InvalidPathException(name, "trailing dot or space in child name");
        }
        if (PathGuards.isReservedName(name)) {
            throw new InvalidPathException(name, "reserved device name");
        }
        return name;
    }
}
