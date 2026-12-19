// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.files.PathGuards;

/**
 * The files that the operands of a {@code tests-} command name: a path names one regular file, and a word with {@code *},
 * {@code ?}, {@code [} or <code>{</code> is a glob, read by this tool (not the shell, so a quoted glob works on every system)
 * from the longest part of it that has none of these characters; {@code **} crosses folders. Links are not followed. The files
 * come sorted, each once, at most {@value #MAX_FILES}.
 */
public final class TestFileSet {

    /** The most files of one command. */
    public static final int MAX_FILES = 10_000;

    private TestFileSet() {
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
        Path path = parse(operand);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, operand);
        }
        return path.toAbsolutePath().normalize();
    }

    private static List<Path> glob(String operand) {
        String normalized = operand.replace('\\', '/');
        String[] parts = normalized.split("/", -1);
        int fixed = 0;
        while (fixed < parts.length - 1 && !isGlob(parts[fixed])) {
            fixed++;
        }
        String base = String.join("/", java.util.Arrays.copyOfRange(parts, 0, fixed));
        String pattern = String.join("/", java.util.Arrays.copyOfRange(parts, fixed, parts.length));
        Path root = (base.isEmpty() && normalized.startsWith("/") ? parse("/") : parse(base.isEmpty() ? "." : base))
                .toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        } catch (IllegalArgumentException invalid) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, invalid, operand);
        }
        int depth = pattern.contains("**") ? Integer.MAX_VALUE : parts.length - fixed;
        List<Path> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root, depth)) {
            walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> matcher.matches(root.relativize(p))).limit(MAX_FILES + 1L).forEach(found::add);
        } catch (IOException | UncheckedIOException unreadable) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, unreadable, operand);
        }
        return found;
    }

    private static Path parse(String raw) {
        try {
            return PathGuards.userPath(raw);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, invalid, raw);
        }
    }
}
