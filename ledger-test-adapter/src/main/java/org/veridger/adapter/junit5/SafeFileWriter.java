// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serial;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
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

    private static final System.Logger LOG = System.getLogger(SafeFileWriter.class.getName());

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

    /**
     * A path that is refused for its text alone, whatever the file system holds: nothing is written or cleared through it. A
     * refusal for what stands at a path or on the way to it (a link, a folder, a permission) is an {@link IOException} of
     * another class.
     */
    static final class UnusablePathException extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        private UnusablePathException(String message) {
            super(message);
        }
    }

    /** Validates {@code raw} against UNC, device, reserved-name, and link-traversal hazards. */
    static Path validatePath(@Nullable String raw) throws IOException {
        if (raw == null || raw.isBlank()) {
            throw new UnusablePathException("the path must not be blank");
        }
        if (raw.indexOf('\0') >= 0) {
            throw new UnusablePathException("the path must not contain NUL character");
        }
        if (DIRECTION_CONTROL.matcher(raw).find()) {
            throw new UnusablePathException("the path must not contain a text direction control");
        }
        if (INVISIBLE_EDGE.matcher(raw).find()) {
            throw new UnusablePathException("the path must not start or end with white space or a control character");
        }
        if (isUncOrDevicePath(raw) || isObjectManagerPath(raw)) {
            throw new UnusablePathException("UNC and device paths are not permitted");
        }
        if (isDriveRelativePath(raw)) {
            throw new UnusablePathException("drive-relative paths are not permitted");
        }
        String[] given = raw.split("[\\\\/]+");
        for (int i = 0; i < given.length; i++) {
            String segment = given[i];
            if (isReservedWindowsName(segment)) {
                throw new UnusablePathException("reserved device name in the path: " + segment);
            }
            boolean drive = i == 0 && segment.length() == 2 && startsWithDrive(segment);
            if (segment.indexOf(':') >= 0 && !drive) {
                throw new UnusablePathException("alternate data streams are not permitted in the path: " + segment);
            }
        }
        Path path;
        try {
            path = normalized(Path.of(raw));
        } catch (InvalidPathException invalid) {
            UnusablePathException refused = new UnusablePathException("invalid path");
            refused.initCause(invalid);
            throw refused;
        }
        Path root = path.getRoot();
        if (root != null && root.toString().startsWith("\\\\")) {
            throw new UnusablePathException("UNC root paths are not permitted");
        }
        for (Path segment : path) {
            String name = segment.toString();
            if (isReservedWindowsName(name)) {
                throw new UnusablePathException("reserved device name in the path: " + name);
            }
        }
        if (path.getParent() == null) {
            throw new UnusablePathException("the path must have a parent directory");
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

    /**
     * The file beside the output at {@code rawPath} whose name ends with {@code ending}, with the folders of the output made:
     * the output is held to the rules of a written file, and so is the file beside it.
     */
    static Path besideOutput(String rawPath, String ending) throws IOException {
        Path target = validatePath(rawPath);
        Path parent = target.getParent();
        rejectExistingLinksAlongAncestors(parent);
        Files.createDirectories(parent);
        rejectExistingLinksAlongAncestors(parent);
        Path beside = parent.resolve(target.getFileName() + ending);
        rejectSymlinkOrDirectoryTarget(beside);
        return beside;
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
        writeLinesAtomically(rawPath, lines, SafeFileWriter::moveAtomically);
    }

    /**
     * Clears a stale output at {@code rawPath}, a plain regular file, without following symbolic links or touching
     * directories, before a new test plan runs or after a fatal adapter error: deletes it, and when it cannot be deleted
     * (a folder that refuses the removal of its entries), empties it, so that what is left is a file without a header,
     * which the server refuses, never the content of an earlier run.
     *
     * <p>Another process may put another folder where this one stood between the checks and the removal, so the folder
     * is held open from before the last check. Where it can remove a name within itself ({@link SecureDirectoryStream}),
     * the removal stays in the folder that was checked. Elsewhere the file is held open too, which keeps the folders above
     * it from being renamed; a file that cannot be opened there is left as it is, since its removal could reach another.
     *
     * @throws IOException when the file cannot be held, or can be neither deleted nor emptied; the failure to empty it is
     *         suppressed
     */
    static void clearStaleOutput(@Nullable String rawPath) throws IOException {
        clearStaleOutput(rawPath, (file, removal) -> removal.run());
    }

    static void clearStaleOutput(@Nullable String rawPath, Deleter deleter) throws IOException {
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
        Path parent = target.getParent();
        try (DirectoryStream<Path> folder = Files.newDirectoryStream(parent);
                FileChannel _ = heldFile(folder, target)) {
            requireOpened(folder, parent);
            try {
                deleter.delete(target, () -> remove(folder, target));
            } catch (IOException notDeleted) {
                try {
                    empty(folder, target);
                } catch (IOException notEmptied) {
                    notDeleted.addSuppressed(notEmptied);
                    throw notDeleted;
                }
            }
        } catch (NoSuchFileException gone) {
            LOG.log(System.Logger.Level.DEBUG, "the stale output is gone already: " + gone.getFile());
        }
    }

    /** The open file that keeps its folders in place, where the folder cannot remove a name within itself. */
    private static @Nullable FileChannel heldFile(DirectoryStream<Path> folder, Path target) throws IOException {
        return folder instanceof SecureDirectoryStream<Path>
                ? null
                : FileChannel.open(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    /** Requires that {@code folder} is the one that stands at {@code path} now, with no link on the way to it. */
    private static void requireOpened(DirectoryStream<Path> folder, Path path) throws IOException {
        rejectExistingLinksAlongAncestors(path);
        if (folder instanceof SecureDirectoryStream<Path> held) {
            Object opened = held.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey();
            BasicFileAttributes there = readNoFollowOrNull(path);
            if (there == null || !Objects.equals(opened, there.fileKey())) {
                throw new IOException("the folder was replaced while it was opened: " + path);
            }
        }
    }

    private static void remove(DirectoryStream<Path> folder, Path target) throws IOException {
        if (folder instanceof SecureDirectoryStream<Path> held) {
            held.deleteFile(target.getFileName());
        } else {
            Files.delete(target);
        }
    }

    private static void empty(DirectoryStream<Path> folder, Path target) throws IOException {
        Set<OpenOption> options = Set.of(StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                LinkOption.NOFOLLOW_LINKS);
        try (SeekableByteChannel _ = folder instanceof SecureDirectoryStream<Path> held
                ? held.newByteChannel(target.getFileName(), options)
                : Files.newByteChannel(target, options)) {
            // opening it has emptied it
        }
    }

    /**
     * Writes into a new temporary file beside the target and moves it there. A failed write removes nothing: a file can be
     * removed by its path only, and by the time of the removal anything may stand there. The failure names the temporary file
     * that is left, as a suppressed exception.
     */
    static void writeLinesAtomically(String rawPath, List<String> lines, AtomicReplacer replacer) throws IOException {
        Path target = validatePath(rawPath);
        Path parent = target.getParent();
        rejectExistingLinksAlongAncestors(parent);
        Files.createDirectories(parent);
        rejectExistingLinksAlongAncestors(parent);
        rejectSymlinkOrDirectoryTarget(target);

        Path temp = Files.createTempFile(parent, ".veridger-adapter-", ".tmp");
        byte[] content;
        try {
            rejectExistingLinksAlongAncestors(parent);
            // the file has been made: a path that leads elsewhere by now must not make or follow one there
            try (OutputStream out = Files.newOutputStream(temp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                content = encoded(lines);
                out.write(content);
            }
            // the folders may have been replaced while the lines were written
            rejectExistingLinksAlongAncestors(parent);
            rejectSymlinkOrDirectoryTarget(target);
            replacer.move(temp, target);
        } catch (IOException | RuntimeException failed) {
            failed.addSuppressed(new IOException("the temporary file was not removed; delete it if it is still there: " + temp));
            throw failed;
        }
        requireWritten(target, content);
    }

    /** The lines with LF ends in UTF-8; a text that has no UTF-8 form is refused. */
    private static byte[] encoded(List<String> lines) throws IOException {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            text.append(line).append('\n');
        }
        ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
        byte[] content = new byte[bytes.remaining()];
        bytes.get(content);
        return content;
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

    /** Runs the removal of a stale output, at the moment all checks have passed. */
    @FunctionalInterface
    interface Deleter {
        void delete(Path file, Removal removal) throws IOException;
    }

    @FunctionalInterface
    interface Removal {
        void run() throws IOException;
    }

    /** Requires the file at the target of the move to be a regular file, no link, that holds exactly what was written. */
    private static void requireWritten(Path target, byte[] content) throws IOException {
        try {
            rejectExistingLinksAlongAncestors(target.getParent());
        } catch (IOException replaced) {
            throw new IOException("the written file cannot be told, for its folder was replaced: " + target, replaced);
        }
        if (!holds(target, content)) {
            throw new IOException("the written file was replaced after it was moved: " + target);
        }
    }

    private static boolean holds(Path file, byte[] content) throws IOException {
        BasicFileAttributes found = readNoFollowOrNull(file);
        if (found == null || !found.isRegularFile() || found.size() != content.length) {
            return false;
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return Arrays.equals(content, in.readNBytes(content.length + 1));
        } catch (NoSuchFileException gone) {
            return false;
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
