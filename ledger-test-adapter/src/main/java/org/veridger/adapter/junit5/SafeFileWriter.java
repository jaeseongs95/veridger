// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Cross-platform safe NDJSON file writer, which checks the given path before it atomically replaces the target file. It
 * rejects white space and control characters at an edge of the path (it is never trimmed), UNC/mixed-slash UNC paths, Windows
 * device prefixes ({@code \\?\}, {@code \??\}), reserved device names, characters that change the direction of text, and
 * alternate data streams (a colon outside the drive). It also rejects symbolic links and NTFS junctions (via
 * {@link LinkOption#NOFOLLOW_LINKS}) on the target and its ancestor directories, and a link or a file that a {@code ..} of the
 * given path steps back out of. The rules are those of the path checks of the ledger tools; this adapter keeps its own copy
 * because it has no runtime dependencies. The files and folders that a program of this adapter is told to read are held to the same
 * rules ({@link #givenInput}, {@link #givenFolder}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class SafeFileWriter {

    private static final Set<String> RESERVED_WINDOWS_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$", "CLOCK$",
            "COM0", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "COM¹", "COM²", "COM³",
            "LPT0", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9", "LPT¹", "LPT²", "LPT³");

    /** A character that embeds, overrides or isolates the direction of text, so that a name reads as another one. */
    private static final Pattern DIRECTION_CONTROL = Pattern.compile("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]");

    /** A white space or control character. */
    private static final String INVISIBLE = "[\\x00-\\x20\\x7F-\\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]";

    /** A white space or control character at the start or the end of a path, which one program would cut and another keep. */
    private static final Pattern INVISIBLE_EDGE = Pattern.compile(INVISIBLE + "\\z|\\A" + INVISIBLE);

    /** Validates {@code raw} against UNC, device, reserved-name, and link-traversal hazards. */
    static Path validatePath(@Nullable String raw) throws IOException {
        if (raw == null || raw.isBlank()) {
            throw new IOException("the path must not be blank");
        }
        if (raw.indexOf('\0') >= 0) {
            throw new IOException("the path must not contain NUL character");
        }
        if (DIRECTION_CONTROL.matcher(raw).find()) {
            throw new IOException("the path must not contain a text direction control");
        }
        if (INVISIBLE_EDGE.matcher(raw).find()) {
            throw new IOException("the path must not start or end with white space or a control character");
        }
        if (isUncOrDevicePath(raw) || isObjectManagerPath(raw)) {
            throw new IOException("UNC and device paths are not permitted");
        }
        if (isDriveRelativePath(raw)) {
            throw new IOException("drive-relative paths are not permitted");
        }
        String[] given = raw.split("[\\\\/]+");
        for (int i = 0; i < given.length; i++) {
            String segment = given[i];
            if (isReservedWindowsName(segment)) {
                throw new IOException("reserved device name in the path: " + segment);
            }
            boolean drive = i == 0 && segment.length() == 2 && startsWithDrive(segment);
            if (segment.indexOf(':') >= 0 && !drive) {
                throw new IOException("alternate data streams are not permitted in the path: " + segment);
            }
        }
        Path path;
        try {
            path = normalized(Path.of(raw));
        } catch (InvalidPathException invalid) {
            throw new IOException("invalid path", invalid);
        }
        Path root = path.getRoot();
        if (root != null && root.toString().startsWith("\\\\")) {
            throw new IOException("UNC root paths are not permitted");
        }
        for (Path segment : path) {
            String name = segment.toString();
            if (isReservedWindowsName(name)) {
                throw new IOException("reserved device name in the path: " + name);
            }
        }
        if (path.getParent() == null) {
            throw new IOException("the path must have a parent directory");
        }
        return path;
    }

    /** The file {@code raw} that a person names to be read, with no link among the folders above it. */
    static Path givenInput(String raw) throws IOException {
        Path file = validatePath(raw);
        rejectExistingLinksAlongAncestors(file.getParent());
        return file;
    }

    /** The folder {@code raw} that a person names to be read: neither it nor a folder above it may be a link. */
    static Path givenFolder(String raw) throws IOException {
        Path folder = validatePath(raw);
        rejectExistingLinksAlongAncestors(folder);
        return folder;
    }

    /** The absolute, normalized form of {@code given}, refused when a {@code ..} in it steps back out of a link or a file. */
    static Path normalized(Path given) throws IOException {
        Path absolute = given.toAbsolutePath();
        rejectLinksSteppedOutOf(absolute);
        return absolute.normalize();
    }

    /**
     * Refuses a {@code ..} of {@code absolute} that steps back out of a symbolic link, a reparse point or a file: a POSIX
     * system resolves the link before its parent, so the folder written to would not be the one the normalized path names,
     * and a file has no parent to step back to.
     */
    private static void rejectLinksSteppedOutOf(Path absolute) throws IOException {
        Path current = absolute.getRoot();
        for (Path segment : absolute) {
            String name = segment.toString();
            if ("..".equals(name)) {
                BasicFileAttributes attrs = current == null ? null : readNoFollowOrNull(current);
                if (attrs != null && (attrs.isSymbolicLink() || attrs.isOther())) {
                    throw new IOException("refusing to step back out of a symlink or reparse point: " + current);
                }
                if (attrs != null && !attrs.isDirectory()) {
                    throw new IOException("refusing to step back out of a file: " + current);
                }
                Path parent = current == null ? null : current.getParent();
                current = parent == null ? absolute.getRoot() : parent;
            } else if (!".".equals(name)) {
                current = current == null ? segment : current.resolve(segment);
            }
        }
    }

    /** Atomically writes UTF-8 NDJSON lines (LF endings, no BOM) to {@code rawPath}. */
    static void writeLinesAtomically(String rawPath, List<String> lines) throws IOException {
        writeLinesAtomically(rawPath, lines, SafeFileWriter::moveAtomically, Files::deleteIfExists);
    }

    /**
     * Clears a stale output at {@code rawPath}, a plain regular file, without following symbolic links or touching
     * directories, before a new test plan runs or after a fatal adapter error: deletes it, and when it cannot be deleted
     * (a folder that refuses the removal of its entries), empties it, so that what is left is a file without a header,
     * which the server refuses, never the content of an earlier run.
     *
     * @throws IOException when the file can be neither deleted nor emptied; the failure to empty it is suppressed
     */
    static void clearStaleOutput(@Nullable String rawPath) throws IOException {
        clearStaleOutput(rawPath, Files::deleteIfExists);
    }

    static void clearStaleOutput(@Nullable String rawPath, TempCleaner deleter) throws IOException {
        if (rawPath == null || rawPath.isBlank()) {
            return;
        }
        Path target = givenInput(rawPath);
        BasicFileAttributes attrs = readNoFollowOrNull(target);
        if (attrs == null) {
            return;
        }
        if (attrs.isSymbolicLink() || attrs.isOther() || attrs.isDirectory()) {
            return;
        }
        try {
            deleter.deleteIfExists(target);
        } catch (IOException notDeleted) {
            try {
                rejectExistingLinksAlongAncestors(target.getParent());
                Files.write(target, new byte[0], StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                        LinkOption.NOFOLLOW_LINKS);
            } catch (IOException notEmptied) {
                notDeleted.addSuppressed(notEmptied);
                throw notDeleted;
            }
        }
    }

    static void writeLinesAtomically(String rawPath, List<String> lines,
            AtomicReplacer replacer, TempCleaner cleaner) throws IOException {
        Path target = validatePath(rawPath);
        Path parent = target.getParent();
        rejectExistingLinksAlongAncestors(parent);
        Files.createDirectories(parent);
        rejectExistingLinksAlongAncestors(parent);
        rejectSymlinkOrDirectoryTarget(target);

        Path temp = Files.createTempFile(parent, ".veridger-adapter-", ".tmp");
        try (TemporaryFile guard = new TemporaryFile(temp, cleaner)) {
            rejectExistingLinksAlongAncestors(parent);
            // the file has been made: a path that leads elsewhere by now must not make or follow one there
            try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                for (String line : lines) {
                    writer.write(line);
                    writer.write('\n');
                }
            }
            // the folders may have been replaced while the lines were written
            rejectExistingLinksAlongAncestors(parent);
            rejectSymlinkOrDirectoryTarget(target);
            replacer.move(temp, target);
            guard.moved(target);
        }
    }

    private static void moveAtomically(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @FunctionalInterface
    interface AtomicReplacer {
        void move(Path temp, Path target) throws IOException;
    }

    @FunctionalInterface
    interface TempCleaner {
        void deleteIfExists(Path temp) throws IOException;
    }

    /**
     * A temporary file in a folder without links above it, which is removed at the end unless it was moved. When a link or another
     * folder has taken the place of one of its folders, the path leads elsewhere and the file there is another one: nothing is
     * removed then, and the failure names what is left. After a move, the file at the target has to be the one that was written.
     *
     * <p>The file is told from another one of its name by its key. Where the system gives no key (Windows), a second name of the
     * file, a hard link beside it ending in {@code .id}, tells it: the system compares the files themselves
     * ({@link Files#isSameFile}), which a time of making cannot do, for files made within the same tick of the clock share it.
     * Where no such link can be made, the file is never removed and the failure names it. Neither the file nor the second name is
     * followed when it is a link. The second name is removed at every end, unless its folder was replaced or another file has
     * taken its place (a second name of the file shares the time of its making): what stays then is named by the failure.
     * Nothing is removed or looked up through a link or a junction above the file.
     */
    static final class TemporaryFile implements AutoCloseable {
        private final Path path;
        private final TempCleaner cleaner;
        private final @Nullable Object key;
        private final @Nullable Path anchor;
        private final FileTime made;
        private @Nullable Path target;

        TemporaryFile(Path path, TempCleaner cleaner) throws IOException {
            this.path = path;
            this.cleaner = cleaner;
            BasicFileAttributes created = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            this.key = created.fileKey();
            this.made = created.creationTime();
            this.anchor = key == null ? anchorOf(path) : null;
        }

        /** The second name of the file, or null where the file system makes none. */
        private static @Nullable Path anchorOf(Path path) {
            try {
                return Files.createLink(path.resolveSibling(path.getFileName() + ".id"), path);
            } catch (IOException | UnsupportedOperationException notMade) {
                return null;
            }
        }

        void moved(Path target) {
            this.target = target;
        }

        @Override
        public void close() throws IOException {
            if (target != null) {
                requireWritten(target);
            } else {
                removeTemporary();
            }
        }

        private void requireWritten(Path written) throws IOException {
            // the file is looked at before the second name goes, which tells it where it has no key
            try (Closeable _ = this::removeAnchor) {
                try {
                    rejectExistingLinksAlongAncestors(written.getParent());
                } catch (IOException replaced) {
                    throw new IOException("the written file cannot be told, for its folder was replaced: " + written, replaced);
                }
                if ((key != null || anchor != null) && isNotTheFile(written)) {
                    throw new IOException("the written file was replaced after it was moved: " + written);
                }
            }
        }

        private void removeTemporary() throws IOException {
            try {
                rejectExistingLinksAlongAncestors(path.getParent());
            } catch (IOException replaced) {
                String left = anchor == null ? path.toString() : path + " (second name " + anchor + ")";
                throw new IOException("the temporary file was not removed, for its folder was replaced: " + left, replaced);
            }
            try (Closeable _ = this::removeAnchor) {
                if (readNoFollowOrNull(path) == null) {
                    return;
                }
                if (isNotTheFile(path)) {
                    throw new IOException("the temporary file was not removed, for another one has taken its place: " + path);
                }
                cleaner.deleteIfExists(path);
            }
        }

        /**
         * Removes the second name; a link that took its place is removed itself, never what it leads to. Behind a replaced
         * folder, and where another file has taken the name, nothing is removed.
         */
        private void removeAnchor() throws IOException {
            if (anchor == null) {
                return;
            }
            try {
                rejectExistingLinksAlongAncestors(anchor.getParent());
            } catch (IOException replaced) {
                throw new IOException("the second name was not removed, for its folder was replaced: " + anchor, replaced);
            }
            BasicFileAttributes found = readNoFollowOrNull(anchor);
            if (found != null && found.isRegularFile() && !Objects.equals(made, found.creationTime()) && !namesTarget()) {
                throw new IOException("the second name was not removed, for another file has taken its place: " + anchor);
            }
            Files.deleteIfExists(anchor);
        }

        /**
         * Whether the second name leads to the file at the target of the move, so that removing the name loses nothing. The time of
         * making cannot tell that after a move: NTFS gives a file that takes a name removed shortly before the time of making of
         * the file that had it (file system tunnelling), and the second name shows the new time too.
         */
        private boolean namesTarget() throws IOException {
            return target != null && !leadsElsewhere(target);
        }

        /** Whether {@code file} is not the one that was made: nothing, a link, no regular file or another file. */
        private boolean isNotTheFile(Path file) throws IOException {
            BasicFileAttributes found = readNoFollowOrNull(file);
            if (found == null || !found.isRegularFile()) {
                return true;
            }
            if (key != null) {
                return !Objects.equals(key, found.fileKey());
            }
            // a second name that a link replaced tells nothing: the system would follow it
            BasicFileAttributes second = anchor == null ? null : readNoFollowOrNull(anchor);
            return second == null || !second.isRegularFile() || leadsElsewhere(file);
        }

        /** Whether the second name leads to another file than the one at {@code file}, or that one is gone. */
        private boolean leadsElsewhere(Path file) throws IOException {
            try {
                return !Files.isSameFile(file, Objects.requireNonNull(anchor));
            } catch (NoSuchFileException gone) {
                return true;
            }
        }
    }

    private static void rejectExistingLinksAlongAncestors(Path directory) throws IOException {
        Path current = directory.getRoot();
        for (Path segment : directory) {
            current = current.resolve(segment);
            BasicFileAttributes attrs = readNoFollowOrNull(current);
            if (attrs == null) {
                continue;
            }
            if (attrs.isSymbolicLink() || attrs.isOther()) {
                throw new IOException("refusing to traverse symlink or reparse point: " + current);
            }
            if (!attrs.isDirectory()) {
                throw new IOException("ancestor is not a directory: " + current);
            }
        }
    }

    private static void rejectSymlinkOrDirectoryTarget(Path target) throws IOException {
        BasicFileAttributes attrs = readNoFollowOrNull(target);
        if (attrs == null) {
            return;
        }
        if (attrs.isSymbolicLink() || attrs.isOther()) {
            throw new IOException("refusing to write through symlink or reparse point: " + target);
        }
        if (attrs.isDirectory()) {
            throw new IOException("output target is a directory: " + target);
        }
    }

    /** Calls {@code readAttributes(..., NOFOLLOW_LINKS)} directly without a racy {@code exists} pre-check. */
    private static @Nullable BasicFileAttributes readNoFollowOrNull(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    static boolean isUncOrDevicePath(String raw) {
        if (raw.length() < 2) {
            return false;
        }
        char c0 = raw.charAt(0);
        char c1 = raw.charAt(1);
        return (c0 == '\\' || c0 == '/') && (c1 == '\\' || c1 == '/');
    }

    /** Whether {@code raw} starts with the prefix {@code \??\} that Windows passes through to the object manager. */
    static boolean isObjectManagerPath(String raw) {
        return raw.length() >= 3 && (raw.charAt(0) == '\\' || raw.charAt(0) == '/') && raw.charAt(1) == '?'
                && raw.charAt(2) == '?' && (raw.length() == 3 || raw.charAt(3) == '\\' || raw.charAt(3) == '/');
    }

    static boolean isDriveRelativePath(String raw) {
        return startsWithDrive(raw) && (raw.length() == 2 || (raw.charAt(2) != '\\' && raw.charAt(2) != '/'));
    }

    /** Whether {@code raw} starts with an ASCII letter and a colon. */
    private static boolean startsWithDrive(String raw) {
        if (raw.length() < 2 || raw.charAt(1) != ':') {
            return false;
        }
        int lower = raw.charAt(0) | 0x20;
        return lower >= 'a' && lower <= 'z';
    }

    static boolean isReservedWindowsName(String segment) {
        String trimmed = segment;
        while (trimmed.endsWith(".") || trimmed.endsWith(" ")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        int cut = 0;
        while (cut < trimmed.length() && trimmed.charAt(cut) != '.' && trimmed.charAt(cut) != ':') {
            cut++;
        }
        String base = trimmed.substring(0, cut);
        while (base.endsWith(" ") || base.endsWith(".")) {
            base = base.substring(0, base.length() - 1);
        }
        return RESERVED_WINDOWS_NAMES.contains(base.toUpperCase(Locale.ROOT));
    }
}
