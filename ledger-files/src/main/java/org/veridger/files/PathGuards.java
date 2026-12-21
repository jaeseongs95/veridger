// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Shared {@link LinkOption#NOFOLLOW_LINKS} checks so symbolic links and reparse points (including Windows directory
 * junctions, reported with {@link BasicFileAttributes#isOther()}) are refused uniformly before reading, writing, or
 * modifying permissions or ACLs.
 *
 * <p>It is also the one check of a path that a person gives a command ({@link #userPath}): every command that takes a path
 * from its arguments or its input reads it through here, so that they all refuse the same paths.
 */
public final class PathGuards {

    /**
     * A device name of Windows, also with an extension, a stream or trailing spaces and dots ({@code NUL}, {@code con .txt},
     * {@code nul:x}, {@code NUL.}): every name that Microsoft's naming rules for files reserve, the console names
     * {@code CONIN$} and {@code CONOUT$}, and the ports {@code COM0} to {@code COM9} and {@code LPT0} to {@code LPT9} with the
     * superscript digits ({@code COM¹}, {@code LPT³}). Refused on every system, so that a path names the same thing everywhere.
     */
    private static final Pattern RESERVED_NAME = Pattern.compile(
            "^(?:CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|COM[0-9\\u00B9\\u00B2\\u00B3]|LPT[0-9\\u00B9\\u00B2\\u00B3])[ .]*(?:[.:].*)?$",
            Pattern.CASE_INSENSITIVE);

    /** A drive of Windows as the first segment of a path ({@code C:}); a colon anywhere else names a data stream. */
    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:$");

    /** The prefix {@code \??\} that Windows passes through as a path of the object manager, in any mix of separators. */
    private static final Pattern OBJECT_MANAGER_PREFIX = Pattern.compile("^[\\\\/]\\?\\?(?:[\\\\/]|$)");

    private PathGuards() {
    }

    /**
     * The normalized path of {@code raw}, a path that a person gave, relative when it was given relative (the caller decides
     * what it is relative to: the current directory, or the folder of a list that names it): refused ({@link InvalidPathException}) when it is
     * blank, holds a NUL, is a UNC or device path (two leading separators in any mix of {@code /} and {@code \\}, also after
     * normalization, or the prefix {@code \??\}), is relative to the current directory of a drive ({@code C:foo}), or names a
     * device ({@link #RESERVED_NAME})
     * or an alternate data stream (a colon anywhere but in the drive of the first segment, {@code file.txt:stream}) in any
     * segment. Links are not looked at here: see {@link #requirePlainDirectories}.
     */
    public static Path userPath(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidPathException(String.valueOf(raw), "blank path");
        }
        if (raw.indexOf('\0') >= 0) {
            throw new InvalidPathException(raw, "Nul character not allowed");
        }
        String trimmed = raw.strip();
        if (isUncOrDevicePrefix(raw) || isUncOrDevicePrefix(trimmed) || OBJECT_MANAGER_PREFIX.matcher(trimmed).find()) {
            throw new InvalidPathException(raw, "UNC or device path");
        }
        if (isDriveRelative(raw) || isDriveRelative(trimmed)) {
            throw new InvalidPathException(raw, "path relative to the current directory of a drive");
        }
        String[] segments = raw.split("[\\\\/]+");
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if (isReservedName(segment)) {
                throw new InvalidPathException(raw, "device name");
            }
            if (segment.indexOf(':') >= 0 && !(i == 0 && DRIVE.matcher(segment.strip()).matches())) {
                throw new InvalidPathException(raw, "alternate data stream");
            }
        }
        Path given = Path.of(raw).normalize();
        Path normalized = given.toAbsolutePath().normalize();
        Path root = normalized.getRoot();
        if (root != null && isUncOrDevicePrefix(root.toString())) {
            throw new InvalidPathException(raw, "UNC or device path");
        }
        for (int i = 0; i < normalized.getNameCount(); i++) {
            if (isReservedName(normalized.getName(i).toString())) {
                throw new InvalidPathException(raw, "device name");
            }
        }
        return given;
    }

    /** Whether {@code raw} starts with a drive letter and a colon that no separator follows ({@code C:}, {@code c:foo}). */
    public static boolean isDriveRelative(String raw) {
        return raw.length() >= 2 && raw.charAt(1) == ':' && isAsciiLetter(raw.charAt(0))
                && (raw.length() == 2 || !isSeparator(raw.charAt(2)));
    }

    /** Whether {@code segment} is a device name of Windows ({@link #RESERVED_NAME}). */
    public static boolean isReservedName(String segment) {
        return !segment.isEmpty() && RESERVED_NAME.matcher(segment).matches();
    }

    private static boolean isUncOrDevicePrefix(String text) {
        return text.length() >= 2 && isSeparator(text.charAt(0)) && isSeparator(text.charAt(1));
    }

    private static boolean isSeparator(char c) {
        return c == '\\' || c == '/';
    }

    private static boolean isAsciiLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    /**
     * Requires every segment of {@code directory}, from its root down to itself, to be a plain directory: never a symbolic link,
     * a reparse point or another kind of file. A segment that does not exist is refused ({@link NoSuchFileException}) when
     * {@code requireExisting}, else it and what lies below it are taken as to be created.
     *
     * <p>The path is walked as given, not normalized first: a {@code ..} steps back only over a segment already found to be a
     * plain directory, so it means the same here as in the file system. Normalizing first would drop {@code link/..} before the
     * link is looked at, while a POSIX system resolves the link and then its parent.
     */
    public static void requirePlainDirectories(Path directory, boolean requireExisting) throws IOException {
        Path absolute = directory.toAbsolutePath();
        Path root = absolute.getRoot();
        Path current = root;
        for (int i = 0; i < absolute.getNameCount(); i++) {
            Path segment = absolute.getName(i);
            String name = segment.toString();
            if (".".equals(name)) {
                continue;
            }
            if ("..".equals(name)) {
                // the segment stepped back over was checked to be a plain directory: its parent is the lexical one
                Path parent = current == null ? null : current.getParent();
                current = parent == null ? root : parent;
                continue;
            }
            current = current == null ? segment : current.resolve(segment);
            Optional<BasicFileAttributes> attributes = readPlainIfPresent(current);
            if (attributes.isEmpty()) {
                if (requireExisting) {
                    throw new NoSuchFileException(current.toString());
                }
                return;
            }
            if (!attributes.orElseThrow().isDirectory()) {
                throw new FileSystemException(current.toString(), null, "not a directory");
            }
        }
    }

    /**
     * Whether attributes read without following links are those of a symbolic link or a reparse point: a Windows junction
     * reads as a folder and as "other" at once, so a check that asks only whether it is a folder would follow it.
     */
    public static boolean isLinkOrReparse(BasicFileAttributes attributes) {
        return attributes.isSymbolicLink() || attributes.isOther();
    }

    /** Reads attributes without following links and refuses symbolic links or reparse points. */
    public static BasicFileAttributes requireNotLink(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (isLinkOrReparse(attributes)) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
        return attributes;
    }

    /** Reads attributes if {@code path} exists without following links, refusing symbolic links or reparse points. */
    public static Optional<BasicFileAttributes> readPlainIfPresent(Path path) throws IOException {
        try {
            return Optional.of(requireNotLink(path));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
    }

    /** Requires {@code path} to be an existing plain directory (never a symbolic link, reparse point, or regular file). */
    public static BasicFileAttributes requirePlainDirectory(Path path) throws IOException {
        BasicFileAttributes attributes = requireNotLink(path);
        if (!attributes.isDirectory()) {
            throw new FileSystemException(path.toString(), null, "not a directory");
        }
        return attributes;
    }

    /**
     * Verifies every existing ancestor directory of {@code path} (from root downward) is a plain directory, not a link. The
     * folders are walked as given ({@link #requirePlainDirectories}); a path that ends in {@code ..} or {@code .} is checked as
     * the folder it names.
     */
    public static void requireNoLinkAncestors(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        Path last = absolute.getFileName();
        boolean dots = last != null && (".".equals(last.toString()) || "..".equals(last.toString()));
        Path parent = dots ? absolute : absolute.getParent();
        if (parent != null) {
            requirePlainDirectories(parent, false);
        }
    }

    /**
     * The bytes of the plain file at {@code path}, at most {@code maxBytes}: every folder above it must be a plain folder
     * ({@link #requireNoLinkAncestors}), the file is opened without following a link ({@link LinkOption#NOFOLLOW_LINKS}: a
     * POSIX system refuses to open a link, Windows opens the reparse point itself and not what it names), and it must be a
     * regular file once open, so a file swapped for a link between a check and the read never gives the bytes of another
     * file. A file over the limit is a {@link FileSystemException} that says so; a missing file is a
     * {@link NoSuchFileException}.
     */
    public static byte[] readPlainFile(Path path, int maxBytes) throws IOException {
        requireNoLinkAncestors(path);
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            BasicFileAttributes opened = requireNotLink(path);
            if (!opened.isRegularFile()) {
                throw new FileSystemException(path.toString(), null, "not a regular file");
            }
            ByteBuffer buffer = ByteBuffer.allocate(8192);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            long total = 0;
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                total += buffer.remaining();
                if (total > maxBytes) {
                    throw new FileSystemException(path.toString(), null, "larger than " + maxBytes + " bytes");
                }
                out.write(buffer.array(), 0, buffer.remaining());
                buffer.clear();
            }
            return out.toByteArray();
        }
    }
}
