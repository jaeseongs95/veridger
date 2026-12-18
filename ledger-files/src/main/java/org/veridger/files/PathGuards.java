// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import java.util.regex.Pattern;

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
     * A device name of Windows, also with an extension or trailing spaces ({@code NUL}, {@code con .txt}). Refused on every
     * system, so that a path names the same thing everywhere.
     */
    private static final Pattern RESERVED_NAME = Pattern.compile("^(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]) *(?:\\..*|$)",
            Pattern.CASE_INSENSITIVE);

    private PathGuards() {
    }

    /**
     * The normalized path of {@code raw}, a path that a person gave, relative when it was given relative (the caller decides
     * what it is relative to: the current directory, or the folder of a list that names it): refused ({@link InvalidPathException}) when it is
     * blank, holds a NUL, is a UNC or device path (two leading separators in any mix of {@code /} and {@code \\}, also after
     * normalization), is relative to the current directory of a drive ({@code C:foo}), or names a device ({@link #RESERVED_NAME})
     * in any segment. Links are not looked at here: see {@link #requirePlainDirectories}.
     */
    public static Path userPath(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidPathException(String.valueOf(raw), "blank path");
        }
        if (raw.indexOf('\0') >= 0) {
            throw new InvalidPathException(raw, "Nul character not allowed");
        }
        String trimmed = raw.strip();
        if (isUncOrDevicePrefix(raw) || isUncOrDevicePrefix(trimmed)) {
            throw new InvalidPathException(raw, "UNC or device path");
        }
        if (isDriveRelative(raw) || isDriveRelative(trimmed)) {
            throw new InvalidPathException(raw, "path relative to the current directory of a drive");
        }
        for (String segment : raw.split("[\\\\/]+")) {
            if (isReservedName(segment)) {
                throw new InvalidPathException(raw, "device name");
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
     */
    public static void requirePlainDirectories(Path directory, boolean requireExisting) throws IOException {
        Path normalized = directory.toAbsolutePath().normalize();
        Path current = normalized.getRoot();
        for (int i = 0; i < normalized.getNameCount(); i++) {
            Path segment = normalized.getName(i);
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

    /** Reads attributes without following links and refuses symbolic links or reparse points. */
    public static BasicFileAttributes requireNotLink(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther()) {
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

    /** Verifies every existing ancestor directory of {@code path} (from root downward) is a plain directory, not a link. */
    public static void requireNoLinkAncestors(Path path) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            requirePlainDirectories(parent, false);
        }
    }
}
