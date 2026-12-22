// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.TreeSet;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.PlainFile;
import org.veridger.cli.UsageException;
import org.veridger.files.PathGuards;

/**
 * The files that the operands of a {@code tests-} command name: a path names one regular file, and a word with {@code *},
 * {@code ?}, {@code [} or <code>{</code> is a glob, read by this tool (not the shell, so a quoted glob works on every system)
 * from the longest part of it that has none of these characters; {@code **} crosses folders. Links are not followed: every
 * folder above a named file or the start of a glob is a plain folder ({@link PathGuards#requirePlainDirectories}), a named file
 * is a plain file, and the walk of a glob never enters a symbolic link or a reparse point (a Windows junction reads as a folder
 * and as a reparse point at once, so a walk that asks only whether it is a folder would enter it). The files come sorted, each
 * once, at most {@value #MAX_FILES}.
 */
public final class TestFileSet {

    /** The most files of one command. */
    public static final int MAX_FILES = 10_000;

    private TestFileSet() {
    }

    /** Consumes an opened plain regular test file within the lifetime of its channel. */
    @FunctionalInterface
    interface OpenedConsumer {
        void accept(TestFileInput.Opened opened) throws IOException;
    }

    /**
     * Opens {@code file} without following links, verifies that it is the plain regular file it was before it was opened and
     * that every folder above it is a plain folder ({@link PlainFile}), and passes the size read directly from the opened
     * channel to {@link TestFileInput#open} so size measurement never races with a second path lookup.
     */
    static void readPlain(Path file, OpenedConsumer consumer) throws IOException {
        try (FileChannel channel = PlainFile.inspect(file).open(file)) {
            long size = channel.size();
            try (InputStream raw = Channels.newInputStream(channel);
                    TestFileInput.Opened opened = TestFileInput.open(raw, size)) {
                consumer.accept(opened);
            }
        }
    }

    public static List<Path> expand(List<String> operands) {
        TreeSet<Path> files = new TreeSet<>();
        for (String operand : operands) {
            List<Path> found = isGlob(operand) ? glob(operand) : List.of(single(operand));
            if (found.isEmpty()) {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, operand);
            }
            files.addAll(found);
            if (files.size() > MAX_FILES) {
                throw new UsageException(ErrorCode.TESTS_TOO_MANY_FILES, Integer.toString(MAX_FILES));
            }
        }
        return List.copyOf(files);
    }

    private static boolean isGlob(String operand) {
        return operand.indexOf('*') >= 0 || operand.indexOf('?') >= 0 || operand.indexOf('[') >= 0
                || operand.indexOf('{') >= 0;
    }

    private static Path single(String operand) {
        Path path = parse(operand, operand).toAbsolutePath();
        try {
            Path parent = path.getParent();
            if (parent != null) {
                PathGuards.requirePlainDirectories(parent, true);
            }
            if (!PathGuards.requireNotLink(path).isRegularFile()) {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, operand);
            }
        } catch (IOException refused) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, refused, operand);
        }
        return path.normalize();
    }

    private static List<Path> glob(String operand) {
        try {
            // the part with the wildcards is no path of the host, so its text is held to the rules of a path here
            PathGuards.requireSafeText(operand);
        } catch (InvalidPathException refused) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, refused, operand);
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
        Path root = parse(base, operand).toAbsolutePath().normalize();
        try {
            PathGuards.requirePlainDirectories(root, true);
        } catch (NoSuchFileException missing) {
            return List.of();
        } catch (IOException refused) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, refused, operand);
        }
        PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        } catch (IllegalArgumentException invalid) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, invalid, operand);
        }
        int depth = pattern.contains("**") ? Integer.MAX_VALUE : parts.length - fixed;
        List<Path> found = new ArrayList<>();
        try {
            Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), depth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    return attributes.isSymbolicLink() || attributes.isOther() ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (attributes.isRegularFile() && !attributes.isOther() && matcher.matches(root.relativize(file))) {
                        found.add(file);
                    }
                    return found.size() > MAX_FILES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException unreadable) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, unreadable, operand);
        }
        return found;
    }

    /** The path of {@code raw}, all or the first part of {@code operand}, which a refusal names as it was given. */
    private static Path parse(String raw, String operand) {
        try {
            return PathGuards.userPath(raw);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, invalid, operand);
        }
    }
}
