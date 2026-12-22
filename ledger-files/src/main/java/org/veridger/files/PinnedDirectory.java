// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Objects;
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
    static PinnedDirectory open(Path directory) throws IOException {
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
     * Returns the absolute path passed when this handle was opened (or resolved from its parent for
     * {@link #openDirectory(String)}).
     */
    Path path();

    /**
     * Opens and pins a direct plain subdirectory of this directory, refusing links, reparse points, and non-directories.
     */
    PinnedDirectory openDirectory(String name) throws IOException;

    /**
     * Reads all bytes of a direct plain regular file inside this directory without following links or reparse points,
     * rejecting files larger than {@code maxBytes}.
     */
    byte[] readAllBytes(String name, long maxBytes) throws IOException;

    /**
     * Writes {@code content} to a unique temporary file created exclusively inside this directory, flushes it, and
     * replaces {@code name} atomically within this directory. Refuses if {@code name} already exists as a symbolic
     * link, reparse point, or directory.
     */
    void writeAtomic(String name, byte[] content) throws IOException;

    /**
     * Atomically moves a plain regular file {@code sourceName} to {@code targetName} within this directory, replacing a plain
     * file of that name and refusing symbolic links, reparse points, and directories as either source or existing target.
     */
    void moveWithin(String sourceName, String targetName) throws IOException;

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
