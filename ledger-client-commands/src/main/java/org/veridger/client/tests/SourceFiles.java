// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.files.PathGuards;
import org.veridger.testformat.IngestProblem;

/**
 * The source files of tests that the operands of a command name, found and read in one way for every command: a file given by its
 * name, and in a folder every Java file and the JS/TS and Python files with the name of a test. No link is followed.
 */
@Component
@RequiredArgsConstructor
final class SourceFiles {

    static final String ROOT_OPTION = "root";
    static final String LANG = "lang";
    static final String EXCLUDE = "exclude";

    static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    static final int MAX_WALK_DEPTH = 64;

    private static final Set<String> DEFAULT_SKIPPED_DIRS = Set.of(
            ".git", "node_modules", "build", "target", "dist", "out", "coverage",
            ".venv", "venv", "__pycache__", ".tox", ".pytest_cache", ".gradle",
            ".idea", ".next", ".nuxt", ".mypy_cache");

    private static final List<String> JS_EXTENSIONS = List.of(
            ".js", ".ts", ".jsx", ".tsx", ".mjs", ".cjs", ".mts", ".cts");

    /** Lists the entries of one folder; the stream is closed by the caller (the tests count the folders open at once). */
    @FunctionalInterface
    interface DirectoryLister {
        Stream<Path> list(Path directory) throws IOException;
    }

    record SourceFile(Path path, SourceScanLanguage language) {
    }

    /** The files to read in the order of their paths, and how many more were left out because they are too large. */
    record Found(List<SourceFile> files, int tooLarge) {
    }

    private final int maxFiles;
    private final DirectoryLister lister;

    @Autowired
    SourceFiles() {
        this(TestFileSet.MAX_FILES, Files::list);
    }

    /** The files that {@code operands} name, as far as {@code --lang} and {@code --exclude} let them through. */
    Found find(CommandCall call, List<String> operands, Path projectRoot, ApplicationArguments arguments) {
        Set<SourceScanLanguage> languages = languages(CliOptions.valueOrNull(arguments, LANG));
        List<PathGlob> excludes = excludes(arguments.getOptionValues(EXCLUDE));
        List<SourceFile> named = collect(call, operands, projectRoot, languages, excludes);
        if (named.isEmpty()) {
            throw new UsageException(ClientErrorCode.TESTS_NO_FILES, String.join(", ", operands));
        }
        List<SourceFile> files = new ArrayList<>(named.size());
        int tooLarge = 0;
        for (SourceFile file : named) {
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(file.path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unreadable) {
                throw invalid(call, file.path, IngestProblem.UNREADABLE, unreadable);
            }
            if (PathGuards.isLinkOrReparse(attrs) || !attrs.isRegularFile()) {
                continue;
            }
            if (attrs.size() > MAX_FILE_BYTES) {
                tooLarge++;
            } else {
                files.add(file);
            }
        }
        return new Found(List.copyOf(files), tooLarge);
    }

    /** The text of a source file, which must be UTF-8; a byte order mark is its first character. */
    String text(CommandCall call, Path file) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(PathGuards.readPlainFile(file, MAX_FILE_BYTES))).toString();
        } catch (CharacterCodingException notUtf8) {
            throw invalid(call, file, IngestProblem.BAD_ENCODING, notUtf8);
        } catch (IOException unreadable) {
            throw invalid(call, file, IngestProblem.UNREADABLE, unreadable);
        }
    }

    /** The plain folder that {@code --root} names, or the one of the call. */
    static Path root(CommandCall call, ApplicationArguments arguments) {
        String raw = CliOptions.valueOrNull(arguments, ROOT_OPTION);
        if (raw == null) {
            return call.folder().normalize();
        }
        Path root = call.input(raw, ErrorCode.INVALID_OPTION_VALUE);
        try {
            BasicFileAttributes attrs = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (PathGuards.isLinkOrReparse(attrs) || !attrs.isDirectory()) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        } catch (IOException missing) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, missing);
        }
        return root;
    }

    /** The path of {@code file} below the project root with {@code /} between folders; the name alone of a file elsewhere. */
    static String relativize(Path file, Path projectRoot) {
        Path normFile = file.normalize();
        if (normFile.startsWith(projectRoot)) {
            return projectRoot.relativize(normFile).toString().replace('\\', '/');
        }
        return normFile.getFileName().toString();
    }

    private static FailureException invalid(CommandCall call, Path path, IngestProblem problem, @Nullable IOException cause) {
        String reason = call.messages().get(TestsConvertCommand.problemKey(problem));
        return cause == null ? new FailureException(ClientErrorCode.TESTS_FILE_INVALID, path.toString(), reason, "0")
                : new FailureException(ClientErrorCode.TESTS_FILE_INVALID, cause, path.toString(), reason, "0");
    }

    private List<SourceFile> collect(CommandCall call, List<String> operands, Path projectRoot,
            Set<SourceScanLanguage> languages, List<PathGlob> excludes) {
        Map<Path, SourceScanLanguage> found = new LinkedHashMap<>();
        for (String rawOperand : operands) {
            Path path = call.input(rawOperand, ClientErrorCode.TESTS_NO_FILES);
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException missing) {
                throw new UsageException(ClientErrorCode.TESTS_NO_FILES, missing, rawOperand);
            }
            if (PathGuards.isLinkOrReparse(attrs)) {
                throw new UsageException(ClientErrorCode.TESTS_NO_FILES, rawOperand);
            }
            if (attrs.isRegularFile()) {
                SourceScanLanguage lang = languageOfNamedFile(path, languages);
                if (lang != null && passesExcludes(path, projectRoot, excludes)) {
                    found.putIfAbsent(path, lang);
                }
            } else if (attrs.isDirectory()) {
                walkDirectory(call, path, projectRoot, languages, excludes, found, 0);
            } else {
                throw new UsageException(ClientErrorCode.TESTS_NO_FILES, rawOperand);
            }
            if (found.size() > maxFiles) {
                throw new UsageException(ClientErrorCode.TESTS_TOO_MANY_FILES, Integer.toString(maxFiles));
            }
        }
        List<SourceFile> ordered = new ArrayList<>(found.size());
        found.entrySet().stream()
                .sorted(Comparator.comparing(e -> e.getKey().toString()))
                .forEach(e -> ordered.add(new SourceFile(e.getKey(), e.getValue())));
        return ordered;
    }

    /**
     * Walks one folder. Its entries are listed and the listing is closed before any subfolder is entered, so a walk holds one
     * open folder at a time however deep it goes.
     */
    private void walkDirectory(CommandCall call, Path dir, Path projectRoot, Set<SourceScanLanguage> languages,
            List<PathGlob> excludes, Map<Path, SourceScanLanguage> found, int depth) {
        if (depth > MAX_WALK_DEPTH) {
            throw invalid(call, dir, IngestProblem.UNREADABLE, null);
        }
        for (Path child : sortedEntries(call, dir)) {
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unreadable) {
                throw invalid(call, dir, IngestProblem.UNREADABLE, unreadable);
            }
            if (PathGuards.isLinkOrReparse(attrs)) {
                continue;
            }
            String fileName = child.getFileName().toString();
            if (attrs.isDirectory()) {
                if (!DEFAULT_SKIPPED_DIRS.contains(fileName) && passesExcludes(child, projectRoot, excludes)) {
                    walkDirectory(call, child, projectRoot, languages, excludes, found, depth + 1);
                    if (found.size() > maxFiles) {
                        return;
                    }
                }
            } else if (attrs.isRegularFile()) {
                SourceScanLanguage lang = languageOfWalkedFile(fileName, languages);
                if (lang != null && passesExcludes(child, projectRoot, excludes)) {
                    found.putIfAbsent(child, lang);
                    if (found.size() > maxFiles) {
                        return;
                    }
                }
            }
        }
    }

    /** The entries of {@code dir} by name; the listing is closed when this returns. */
    private List<Path> sortedEntries(CommandCall call, Path dir) {
        try (Stream<Path> stream = lister.list(dir)) {
            return stream.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        } catch (IOException unreadable) {
            throw invalid(call, dir, IngestProblem.UNREADABLE, unreadable);
        }
    }

    private static @Nullable SourceScanLanguage languageOfNamedFile(Path path, Set<SourceScanLanguage> allowed) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".java")) {
            return allowed.contains(SourceScanLanguage.JAVA) ? SourceScanLanguage.JAVA : null;
        }
        if (name.endsWith(".py")) {
            return allowed.contains(SourceScanLanguage.PYTHON) ? SourceScanLanguage.PYTHON : null;
        }
        for (String ext : JS_EXTENSIONS) {
            if (name.endsWith(ext)) {
                return allowed.contains(SourceScanLanguage.JS) ? SourceScanLanguage.JS : null;
            }
        }
        return null;
    }

    private static @Nullable SourceScanLanguage languageOfWalkedFile(String fileName, Set<SourceScanLanguage> allowed) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".java")) {
            return allowed.contains(SourceScanLanguage.JAVA) ? SourceScanLanguage.JAVA : null;
        }
        if (lower.endsWith(".py") && (lower.startsWith("test_") || lower.endsWith("_test.py"))) {
            return allowed.contains(SourceScanLanguage.PYTHON) ? SourceScanLanguage.PYTHON : null;
        }
        if (allowed.contains(SourceScanLanguage.JS) && isWalkedJsTestFile(lower)) {
            return SourceScanLanguage.JS;
        }
        return null;
    }

    private static boolean isWalkedJsTestFile(String lower) {
        for (String ext : JS_EXTENSIONS) {
            if (!lower.endsWith(ext)) {
                continue;
            }
            String stem = lower.substring(0, lower.length() - ext.length());
            return stem.endsWith(".test") || stem.endsWith(".spec")
                    || stem.endsWith("_test") || stem.endsWith("-test")
                    || stem.startsWith("test_") || stem.startsWith("test-");
        }
        return false;
    }

    private static boolean passesExcludes(Path path, Path projectRoot, List<PathGlob> excludes) {
        if (excludes.isEmpty()) {
            return true;
        }
        Path normalized = path.normalize();
        Path rel = normalized.startsWith(projectRoot) ? projectRoot.relativize(normalized) : normalized.getFileName();
        for (PathGlob matcher : excludes) {
            if (matcher.matches(rel) || matcher.matches(normalized.getFileName())) {
                return false;
            }
        }
        return true;
    }

    private static Set<SourceScanLanguage> languages(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return EnumSet.allOf(SourceScanLanguage.class);
        }
        Set<SourceScanLanguage> set = EnumSet.noneOf(SourceScanLanguage.class);
        for (String part : raw.split(",")) {
            SourceScanLanguage parsed = SourceScanLanguage.parse(part);
            if (parsed == null) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            set.add(parsed);
        }
        if (set.isEmpty()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return set;
    }

    private static List<PathGlob> excludes(@Nullable List<@Nullable String> rawValues) {
        if (rawValues == null || rawValues.isEmpty()) {
            return List.of();
        }
        List<PathGlob> matchers = new ArrayList<>();
        for (String raw : rawValues) {
            if (raw == null || raw.isBlank()) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            try {
                matchers.add(new PathGlob(raw.strip().replace('\\', '/')));
            } catch (IllegalArgumentException invalid) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid);
            }
        }
        return List.copyOf(matchers);
    }
}
