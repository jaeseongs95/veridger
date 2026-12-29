// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Serial;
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
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Shared {@link LinkOption#NOFOLLOW_LINKS} checks so symbolic links and reparse points (including Windows directory
 * junctions, reported with {@link BasicFileAttributes#isOther()}) are refused uniformly before reading, writing, or
 * modifying permissions or ACLs.
 *
 * <p>It is also the one check of a path that a person gives a command ({@link #userPath}): every command that takes a path
 * from its arguments or its input reads it through here, so that they all refuse the same paths.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PathGuards {

    /**
     * A device name of Windows, also with an extension, a stream or trailing spaces and dots ({@code NUL}, {@code con .txt},
     * {@code nul:x}, {@code NUL.}): every name that Microsoft's naming rules for files reserve, the console names
     * {@code CONIN$} and {@code CONOUT$}, the clock {@code CLOCK$}, and the ports {@code COM0} to {@code COM9} and {@code LPT0}
     * to {@code LPT9} with the superscript digits ({@code COM¹}, {@code LPT³}). Refused on every system, so that a path names
     * the same thing everywhere.
     */
    private static final Pattern RESERVED_NAME = Pattern.compile(
            "^(?:CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|CLOCK\\$|COM[0-9\\u00B9\\u00B2\\u00B3]|LPT[0-9\\u00B9\\u00B2\\u00B3])"
                    + " *(?:[.:].*)?$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** A drive of Windows as the first segment of a path ({@code C:}); a colon anywhere else names a data stream. */
    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:$");

    /** The prefix {@code \??\} that Windows passes through as a path of the object manager, in any mix of separators. */
    private static final Pattern OBJECT_MANAGER_PREFIX = Pattern.compile("^[\\\\/]\\?\\?(?:[\\\\/]|$)");

    /** A character that embeds, overrides or isolates the direction of text, so that a name reads as another one. */
    private static final Pattern DIRECTION_CONTROL = Pattern.compile("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]");

    /**
     * A control character, a white space or a byte order mark at the start or the end of a path. Every program that takes a path
     * refuses this same set, whatever its language takes for white space.
     */
    private static final String EDGE_CHARACTER =
            "[\\x00-\\x20\\x7F-\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]";
    private static final Pattern EDGE = Pattern.compile(EDGE_CHARACTER + "\\z|\\A" + EDGE_CHARACTER);

    /** The refusal of a symbolic link or a reparse point, for a caller that has to tell it from a failure to look. */
    public static final class LinkException extends FileSystemException {

        @Serial
        private static final long serialVersionUID = 1L;

        LinkException(Path link) {
            super(link.toString(), null, "symbolic link or reparse point");
        }
    }

    /**
     * The normalized path of {@code raw}, a path that a person gave, relative when it was given relative (the caller decides
     * what it is relative to): refused ({@link InvalidPathException}) when its text is ({@link #requireSafeText}), when it is a
     * UNC or device path after normalization, or when a {@code ..} in it steps back over a link, a reparse point or a file.
     *
     * <p>Normalizing drops {@code link/..} from the path, so no later check could see that link, while the file system may have
     * gone to the parent of what the link names. A {@code ..} is therefore dropped only with a plain directory or with a segment
     * that is not there; a relative path is looked at from the current directory. The links that stay in the path are not looked
     * at here: see {@link #requirePlainDirectories}.
     */
    public static Path userPath(@Nullable String raw) {
        String text = requireSafeText(raw);
        Path given = Path.of(text);
        requireUsable(text, given);
        return given.normalize();
    }

    /** {@link #userPath(String)} for a path that is relative to {@code folder} when it was given relative; absolute, as the folder is. */
    public static Path userPath(Path folder, @Nullable String raw) {
        String text = requireSafeText(raw);
        Path given = folder.resolve(Path.of(text));
        requireUsable(text, given);
        return given.normalize();
    }

    private static void requireUsable(String text, Path given) {
        try {
            requirePlainStepsBack(given);
        } catch (IOException refused) {
            InvalidPathException invalid = new InvalidPathException(text,
                    "steps back over a link, a file or an unreadable folder");
            invalid.initCause(refused);
            throw invalid;
        }
        Path normalized = given.toAbsolutePath().normalize();
        Path root = normalized.getRoot();
        if (root != null && isUncOrDevicePrefix(root.toString())) {
            throw new InvalidPathException(text, "UNC or device path");
        }
        for (int i = 0; i < normalized.getNameCount(); i++) {
            if (isReservedName(normalized.getName(i).toString())) {
                throw new InvalidPathException(text, "device name");
            }
        }
    }

    /**
     * Checks the text of a path (or of a pattern of paths, which is no path of the host) that a person gave, and gives it back:
     * refused ({@link InvalidPathException}) when it is blank, starts or ends with white space or a control character (which one
     * program would cut and another keep), holds a NUL or a character that changes the direction of text, is
     * a UNC or device path (two leading separators in any mix of {@code /} and {@code \\}, or the prefix {@code \??\}), is
     * relative to the current directory of a drive ({@code C:foo}), or names a device ({@link #RESERVED_NAME}) or an alternate
     * data stream (a colon anywhere but in the drive of the first segment, {@code file.txt:stream}) in any segment.
     */
    public static String requireSafeText(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidPathException(String.valueOf(raw), "blank path");
        }
        if (raw.indexOf('\0') >= 0) {
            throw new InvalidPathException(raw, "Nul character not allowed");
        }
        if (hasDirectionControl(raw)) {
            throw new InvalidPathException(raw, "text direction control");
        }
        if (EDGE.matcher(raw).find()) {
            throw new InvalidPathException(raw, "white space or a control character at the start or the end");
        }
        if (isUncOrDevicePrefix(raw) || OBJECT_MANAGER_PREFIX.matcher(raw).find()) {
            throw new InvalidPathException(raw, "UNC or device path");
        }
        if (isDriveRelative(raw)) {
            throw new InvalidPathException(raw, "path relative to the current directory of a drive");
        }
        String[] segments = raw.split("[\\\\/]+");
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if (isReservedName(segment)) {
                throw new InvalidPathException(raw, "device name");
            }
            if (segment.indexOf(':') >= 0 && !(i == 0 && DRIVE.matcher(segment).matches())) {
                throw new InvalidPathException(raw, "alternate data stream");
            }
        }
        return raw;
    }

    /**
     * Requires every segment that a {@code ..} of {@code path} steps back over to be a plain directory, or not there: the check
     * to make before a path is normalized. The links that stay in the path are not looked at.
     */
    public static void requirePlainStepsBack(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        Path current = absolute.getRoot();
        for (Path segment : absolute) {
            String name = segment.toString();
            if ("..".equals(name)) {
                current = stepBack(current);
            } else if (!".".equals(name)) {
                current = current == null ? segment : current.resolve(segment);
            }
        }
    }

    /** The parent of {@code folder}, or the root itself for a root. */
    private static @Nullable Path stepBack(@Nullable Path folder) throws IOException {
        if (folder == null || folder.getParent() == null) {
            return folder;
        }
        Optional<BasicFileAttributes> attributes = readPlainIfPresent(folder);
        if (attributes.isPresent() && !attributes.orElseThrow().isDirectory()) {
            throw new FileSystemException(folder.toString(), null, "not a directory");
        }
        return folder.getParent();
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

    /** Whether {@code text} holds a character that changes the direction of text ({@link #DIRECTION_CONTROL}). */
    static boolean hasDirectionControl(String text) {
        return DIRECTION_CONTROL.matcher(text).find();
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
     * {@code requireExisting}, else it is taken as to be created; a {@code ..} after it leads back to folders that may exist, so
     * the walk goes on.
     *
     * <p>The path is walked as given, not normalized first: a {@code ..} steps back only over a segment already found to be a
     * plain directory (or missing), so it means the same here as in the file system. Normalizing first would drop
     * {@code link/..} before the link is looked at, while a POSIX system resolves the link and then its parent.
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
                continue;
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

    /** Reads attributes without following links and refuses symbolic links or reparse points ({@link LinkException}). */
    public static BasicFileAttributes requireNotLink(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (isLinkOrReparse(attributes)) {
            throw new LinkException(path);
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

    /**
     * The attributes of what stands at {@code path}, empty only when it is known that nothing is there: the path or a folder above it
     * is missing, or a file stands where a folder above it belongs (which some systems report as another failure than a missing path).
     * Every other failure is thrown: a path that cannot be read is not a free one, as {@link Files#exists} would have it.
     */
    public static Optional<BasicFileAttributes> attributesIfPresent(Path path, LinkOption... options) throws IOException {
        try {
            return Optional.of(Files.readAttributes(path, BasicFileAttributes.class, options));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        } catch (IOException unreadable) {
            Path folder = path.toAbsolutePath().getParent();
            if (folder == null || attributesIfPresent(folder).filter(BasicFileAttributes::isDirectory).isPresent()) {
                throw unreadable;
            }
            return Optional.empty();
        }
    }

    /**
     * Whether {@code path} is in {@code folder} or is it, once the links of both are followed ({@link #followed}).
     *
     * @throws IOException when this cannot be told: a part of a path cannot be looked at, or is a link that leads nowhere
     */
    public static boolean leadsInto(Path path, Path folder) throws IOException {
        return followed(path).startsWith(followed(folder));
    }

    /**
     * Where {@code path} leads once its links are followed. What is not there yet is taken below the real path of the nearest folder
     * that is, because it would be made there: a link above a missing folder counts like one above a folder that exists.
     *
     * @throws IOException when a part of the path cannot be looked at, or is a link that leads nowhere
     */
    public static Path followed(Path path) throws IOException {
        Path there = path.toAbsolutePath().normalize();
        Path missing = there.getFileSystem().getPath("");
        while (attributesIfPresent(there, LinkOption.NOFOLLOW_LINKS).isEmpty()) {
            Path parent = there.getParent();
            if (parent == null) {
                return there.resolve(missing);
            }
            missing = there.getFileName().resolve(missing);
            there = parent;
        }
        return there.toRealPath().resolve(missing).normalize();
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
     * POSIX system refuses to open a link, Windows opens the reparse point itself and not what it names), and the folders and
     * the file are looked at again once it is open: they must still be plain and the file the same one
     * ({@link PinnedDirectory#fileKey}), so a file or a folder swapped between a check and the read never gives the bytes of
     * another file. A file over the limit is a {@link FileSystemException} that says so; a missing file is a
     * {@link NoSuchFileException}.
     */
    public static byte[] readPlainFile(Path path, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must not be negative");
        }
        Object checked = plainFileKey(path);
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            if (!Objects.equals(checked, plainFileKey(path))) {
                throw new FileSystemException(path.toString(), null, "changed while it was opened");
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

    /** What tells the plain regular file at {@code path}, below plain folders, from another one ({@code null}: the host does not say). */
    private static @Nullable Object plainFileKey(Path path) throws IOException {
        requireNoLinkAncestors(path);
        BasicFileAttributes attributes = requireNotLink(path);
        if (!attributes.isRegularFile()) {
            throw new FileSystemException(path.toString(), null, "not a regular file");
        }
        return PinnedDirectory.fileKey(path, attributes);
    }
}
