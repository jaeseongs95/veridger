// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.PlainFile;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.UsageException;
import org.veridger.files.PathGuards;
import org.veridger.testformat.TestFileInput;

/**
 * The files that the operands of a {@code tests-} command name: a path names one regular file, and a word with {@code *},
 * {@code ?}, {@code [} or <code>{</code> is a glob, read by this tool (not the shell, so a quoted glob works on every system)
 * from the longest part of it that has none of these characters; {@code **} crosses folders. Links are not followed: every
 * folder above a named file or the start of a glob is a plain folder ({@link PathGuards#requirePlainDirectories}), a named file
 * is a plain file, and the walk of a glob never enters a symbolic link or a reparse point (a Windows junction reads as a folder
 * and as a reparse point at once, so a walk that asks only whether it is a folder would enter it). The files come sorted, each
 * once.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestFileSet {

    /** Consumes an opened plain regular test file within the lifetime of its channel. */
    @FunctionalInterface
    interface OpenedConsumer {
        void accept(TestFileInput.Opened opened) throws IOException;
    }

    /** Consumes the decompressed content of a file within the lifetime of its channel. */
    @FunctionalInterface
    interface ContentConsumer {
        void accept(InputStream content) throws IOException;
    }

    /** Consumes the bytes of a file as they are stored, with their number. */
    @FunctionalInterface
    private interface RawConsumer {
        void accept(InputStream raw, long size) throws IOException;
    }

    /**
     * Opens {@code file} without following links, verifies that it is the plain regular file it was before it was opened and
     * that every folder above it is a plain folder ({@link PlainFile}). The size is read directly from the opened channel for
     * {@link TestFileInput#open}, so size measurement never races with a second path lookup.
     */
    static void readPlain(Path file, OpenedConsumer consumer) throws IOException {
        readChannel(file, (raw, size) -> {
            try (TestFileInput.Opened opened = TestFileInput.open(raw, size)) {
                consumer.accept(opened);
            }
        });
    }

    /** Opens {@code file} as {@link #readPlain} does and gives its content, whatever its format is. */
    static void readContent(Path file, ContentConsumer consumer) throws IOException {
        readChannel(file, (raw, size) -> {
            try (InputStream content = TestFileInput.content(raw, size)) {
                consumer.accept(content);
            }
        });
    }

    private static void readChannel(Path file, RawConsumer consumer) throws IOException {
        try (FileChannel channel = PlainFile.inspect(file).open(file)) {
            long size = channel.size();
            try (InputStream raw = Channels.newInputStream(channel)) {
                consumer.accept(raw, size);
            }
        }
    }

    public static List<Path> expand(CommandCall call, List<String> operands) {
        TreeSet<Path> files = new TreeSet<>();
        for (String operand : operands) {
            List<Path> found = isGlob(operand) ? glob(call, operand) : List.of(single(call, operand));
            if (found.isEmpty()) {
                throw new UsageException(ClientErrorCode.TESTS_NO_FILES, operand);
            }
            files.addAll(found);
        }
        return List.copyOf(files);
    }

    private static boolean isGlob(String operand) {
        return operand.indexOf('*') >= 0 || operand.indexOf('?') >= 0 || operand.indexOf('[') >= 0
                || operand.indexOf('{') >= 0;
    }

    private static Path single(CommandCall call, String operand) {
        Path path = call.input(operand, ClientErrorCode.TESTS_NO_FILES);
        try {
            if (!PathGuards.requireNotLink(path).isRegularFile()) {
                throw new UsageException(ClientErrorCode.TESTS_NO_FILES, operand);
            }
        } catch (IOException refused) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, refused, operand);
        }
        return path;
    }

    private static List<Path> glob(CommandCall call, String operand) {
        try {
            // the part with the wildcards is no path of the host, so its text is held to the rules of a path here
            PathGuards.requireSafeText(operand);
        } catch (InvalidPathException refused) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, refused, operand);
        }
        String normalized = operand.replace('\\', '/');
        String[] parts = normalized.split("/", -1);
        int fixed = 0;
        while (fixed < parts.length - 1 && !isGlob(parts[fixed])) {
            fixed++;
        }
        // the separator stays at the end: without it "/" would be no path and "C:/" the current folder of the drive
        String base = fixed == 0 ? "." : String.join("/", Arrays.copyOfRange(parts, 0, fixed)) + "/";
        String pattern = String.join("/", Arrays.copyOfRange(parts, fixed, parts.length));
        Path root;
        try {
            root = call.path(base);
        } catch (InvalidPathException refused) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, refused, operand);
        }
        try {
            PathGuards.requirePlainDirectories(root, true);
        } catch (NoSuchFileException missing) {
            return List.of();
        } catch (IOException refused) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, refused, operand);
        }
        PathGlob matcher;
        try {
            matcher = new PathGlob(pattern);
        } catch (IllegalArgumentException invalid) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, invalid, operand);
        }
        int depth = pattern.contains("**") ? Integer.MAX_VALUE : parts.length - fixed;
        List<Path> found = new ArrayList<>();
        try {
            Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), depth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    return PathGuards.isLinkOrReparse(attributes) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (attributes.isRegularFile() && !PathGuards.isLinkOrReparse(attributes)
                            && matcher.matches(root.relativize(file))) {
                        found.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException unreadable) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, unreadable, operand);
        }
        return found;
    }
}
