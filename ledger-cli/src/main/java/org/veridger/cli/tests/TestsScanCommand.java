// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestNdjsonWriter;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.TemporaryFile;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.CiUploadClient;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.files.PrivateTemp;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-scan <path>... [--root=<dir>] [--out=<file>] [--lang=java,js,python] [--framework=<name>]
 * [--exclude=<glob>...] [--ci --project=<id> [--milestone=<name>|--milestone-id=<id>] [--oidc]
 * [--oidc-token-file=<file>] [--url=<server>]]}: zero-compile, zero-execution static source analyzer that extracts
 * test cases from Java (JUnit 5/4, TestNG, {@code @VeridgerCase}), JS/TS (Jest, Vitest, {@code node:test},
 * {@code veridgerCase}), and Python (pytest, {@code unittest}, {@code @veridger_case}) source trees into a Veridger
 * test manifest v1 NDJSON file, optionally syncing directly via CI credentials ({@code --ci}).
 */
@Component
public class TestsScanCommand implements Command {

    private static final Logger LOG = LoggerFactory.getLogger(TestsScanCommand.class);

    static final String ROOT = "root";
    static final String OUT = "out";
    static final String LANG = "lang";
    static final String FRAMEWORK = "framework";
    static final String EXCLUDE = "exclude";
    static final String CI = "ci";
    static final String PROJECT = "project";
    static final String MILESTONE = "milestone";
    static final String MILESTONE_ID = "milestone-id";
    static final String OIDC = "oidc";
    static final String OIDC_TOKEN_FILE = "oidc-token-file";
    static final String URL = "url";

    static final String TOOL = "ledger-cli tests-scan";
    static final long MAX_FILE_BYTES = 2L * 1024L * 1024L;
    static final int MAX_WALK_DEPTH = 64;
    private static final int PREVIEW_KEYS = 5;
    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private static final Set<String> DEFAULT_SKIPPED_DIRS = Set.of(
            ".git", "node_modules", "build", "target", "dist", "out", "coverage",
            ".venv", "venv", "__pycache__", ".tox", ".pytest_cache", ".gradle",
            ".idea", ".next", ".nuxt", ".mypy_cache");

    private static final List<String> JS_EXTENSIONS = List.of(
            ".js", ".ts", ".jsx", ".tsx", ".mjs", ".cjs", ".mts", ".cts");

    private static final Set<String> RESERVED_WINDOWS_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private final CiUploadClient ciClient;
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;

    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages) {
        this.ciClient = ciClient;
        this.json = json;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_SCAN;
    }

    @Override
    public Set<String> options() {
        return Set.of(ROOT, OUT, LANG, FRAMEWORK, EXCLUDE, CI, PROJECT, MILESTONE, MILESTONE_ID,
                OIDC, OIDC_TOKEN_FILE, URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        boolean ci = CliOptions.flag(arguments, CI);
        if (!ci) {
            reject(arguments, PROJECT, MILESTONE, MILESTONE_ID, OIDC, OIDC_TOKEN_FILE, URL);
        }

        String framework = CliOptions.valueOrNull(arguments, FRAMEWORK);
        if (framework != null && !FRAMEWORK_NAME.matcher(framework).matches()) {
            throw new UsageException(ErrorCode.TESTS_FRAMEWORK_INVALID, framework);
        }

        Set<SourceScanLanguage> languages = parseLanguages(CliOptions.valueOrNull(arguments, LANG));
        List<PathMatcher> excludes = parseExcludes(arguments.getOptionValues(EXCLUDE));

        String rootOption = CliOptions.valueOrNull(arguments, ROOT);
        Path projectRoot = resolveRoot(rootOption);

        String outOption = CliOptions.valueOrNull(arguments, OUT);
        Path target = outOption == null ? null : checkedOutTarget(outOption);

        String projectId = null;
        String milestone = null;
        String milestoneId = null;
        boolean oidc = false;
        Path oidcTokenFile = null;
        String url = null;
        if (ci) {
            projectId = CliOptions.required(arguments, PROJECT);
            milestone = CliOptions.valueOrNull(arguments, MILESTONE);
            milestoneId = CliOptions.valueOrNull(arguments, MILESTONE_ID);
            if (milestone != null && milestoneId != null) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            oidc = CliOptions.flag(arguments, OIDC);
            String oidcTokenFileText = CliOptions.valueOrNull(arguments, OIDC_TOKEN_FILE);
            if (oidcTokenFileText != null && !oidc) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            oidcTokenFile = oidcTokenFileText == null ? null : checkedOidcTokenFile(oidcTokenFileText);
            url = CliOptions.valueOrNull(arguments, URL);
            ciClient.validateUrl(url);
        }

        ScanOutcome scanned = scanInputs(operands, projectRoot, languages, excludes, framework);

        if (ci) {
            if (scanned.cases.isEmpty()) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, operands.getFirst(),
                        messages.get("tests.problem." + IngestProblem.NO_CASES.name()), "0");
            }
            Path tempDir = null;
            Path tempFile = null;
            try {
                Path uploadFile;
                if (target != null) {
                    writeManifest(target, scanned.cases);
                    uploadFile = target;
                } else {
                    tempDir = PrivateTemp.directory("veridger-scan-");
                    tempFile = tempDir.resolve("manifest.ndjson");
                    writeManifest(tempFile, scanned.cases);
                    uploadFile = tempFile;
                }
                String response = ciClient.upload(new CiUploadClient.Request(uploadFile,
                        TestIngestFormat.TEST_NDJSON.name(), projectId, milestone, milestoneId,
                        null, null, true, oidc, oidcTokenFile, url));
                output.info(response);
            } catch (IOException io) {
                throw new FailureException(ErrorCode.TESTS_OUT_FAILED, io, outOption == null ? "temp" : outOption,
                        io.getClass().getSimpleName());
            } finally {
                deleteQuietly(tempFile);
                deleteQuietly(tempDir);
            }
            return;
        }

        if (target != null) {
            writeManifest(target, scanned.cases);
        }
        output.info(json.writeValueAsString(scanned.toSummary(target)));
    }

    private ScanOutcome scanInputs(List<String> operands, Path projectRoot, Set<SourceScanLanguage> languages,
            List<PathMatcher> excludes, String frameworkOverride) {
        List<FileToScan> files = collectSourceFiles(operands, projectRoot, languages, excludes);
        if (files.isEmpty()) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, String.join(", ", operands));
        }

        Map<String, CaseLine> byKey = new LinkedHashMap<>();
        Map<SourceScanLanguage, Integer> byLanguage = new EnumMap<>(SourceScanLanguage.class);
        int skippedLargeFiles = 0;

        for (FileToScan item : files) {
            long size;
            try {
                BasicFileAttributes attrs = Files.readAttributes(item.path, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || attrs.isOther() || !attrs.isRegularFile()) {
                    continue;
                }
                size = attrs.size();
            } catch (IOException unreadable) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, item.path.toString(),
                        messages.get("tests.problem." + IngestProblem.UNREADABLE.name()), "0");
            }
            if (size > MAX_FILE_BYTES) {
                skippedLargeFiles++;
                continue;
            }
            String source;
            try {
                source = Files.readString(item.path, StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, item.path.toString(),
                        messages.get("tests.problem." + IngestProblem.UNREADABLE.name()), "0");
            }
            String relPath = relativize(item.path, projectRoot);
            List<ScannedTestCase> discovered = switch (item.language) {
                case JAVA -> JavaSourceTestScanner.scan(source, relPath);
                case JS -> JsSourceTestScanner.scan(source, relPath);
                case PYTHON -> PythonSourceTestScanner.scan(source, relPath);
            };
            for (ScannedTestCase raw : discovered) {
                CaseLine line;
                try {
                    line = raw.toCaseLine(frameworkOverride, byKey.size() + 2L);
                } catch (ValidationException | IllegalArgumentException invalid) {
                    throw new FailureException(ErrorCode.TESTS_FILE_INVALID, invalid, item.path.toString(),
                            messages.get("tests.problem." + IngestProblem.BAD_KEY.name()), "0");
                }
                CaseLine existing = byKey.get(line.key().value());
                if (existing == null) {
                    if (byKey.size() >= IngestLimits.MAX_CASES) {
                        throw new FailureException(ErrorCode.TESTS_FILE_INVALID, item.path.toString(),
                                messages.get("tests.problem." + IngestProblem.TOO_MANY_CASES.name()), "0");
                    }
                    byKey.put(line.key().value(), line);
                    byLanguage.merge(raw.language(), 1, Integer::sum);
                } else {
                    // Merge tags and preserve disabled=true across duplicate occurrences
                    Set<String> mergedTags = new TreeSet<>(existing.tags());
                    mergedTags.addAll(line.tags());
                    boolean disabled = existing.disabled() || line.disabled();
                    if (disabled != existing.disabled() || mergedTags.size() != existing.tags().size()) {
                        List<String> validatedTags;
                        try {
                            validatedTags = ScannedTestCase.normalizeTags(new ArrayList<>(mergedTags));
                        } catch (ValidationException | IllegalArgumentException invalid) {
                            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, invalid, item.path.toString(),
                                    messages.get("tests.problem." + IngestProblem.BAD_FIELD.name()), "0");
                        }
                        byKey.put(line.key().value(), new CaseLine(existing.key(), existing.framework(),
                                existing.name(), existing.path(), validatedTags, disabled, existing.line()));
                    }
                }
            }
        }
        return new ScanOutcome(files.size(), skippedLargeFiles, List.copyOf(byKey.values()), byLanguage);
    }

    private record FileToScan(Path path, SourceScanLanguage language) {
    }

    private List<FileToScan> collectSourceFiles(List<String> operands, Path projectRoot,
            Set<SourceScanLanguage> languages, List<PathMatcher> excludes) {
        Map<Path, SourceScanLanguage> found = new LinkedHashMap<>();
        for (String rawOperand : operands) {
            Path path = checkedSafeInputPath(rawOperand, ErrorCode.TESTS_NO_FILES);
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException missing) {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, missing, rawOperand);
            }
            if (attrs.isSymbolicLink() || attrs.isOther()) {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, rawOperand);
            }
            if (attrs.isRegularFile()) {
                SourceScanLanguage lang = detectLanguageForExplicitFile(path, languages);
                if (lang != null && !isExcluded(path, projectRoot, excludes)) {
                    found.putIfAbsent(path, lang);
                }
            } else if (attrs.isDirectory()) {
                walkDirectory(path, projectRoot, languages, excludes, found, 0);
            } else {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, rawOperand);
            }
            if (found.size() > TestFileSet.MAX_FILES) {
                throw new UsageException(ErrorCode.TESTS_TOO_MANY_FILES, Integer.toString(TestFileSet.MAX_FILES));
            }
        }
        List<FileToScan> ordered = new ArrayList<>(found.size());
        found.entrySet().stream()
                .sorted(Comparator.comparing(e -> e.getKey().toString()))
                .forEach(e -> ordered.add(new FileToScan(e.getKey(), e.getValue())));
        return ordered;
    }

    private void walkDirectory(Path dir, Path projectRoot, Set<SourceScanLanguage> languages,
            List<PathMatcher> excludes, Map<Path, SourceScanLanguage> found, int depth) {
        if (depth > MAX_WALK_DEPTH) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, dir.toString(),
                    messages.get("tests.problem." + IngestProblem.UNREADABLE.name()), "0");
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(dir)) {
            children = stream.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        } catch (IOException unreadable) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, dir.toString(),
                    messages.get("tests.problem." + IngestProblem.UNREADABLE.name()), "0");
        }
        for (Path child : children) {
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unreadable) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, child.toString(),
                        messages.get("tests.problem." + IngestProblem.UNREADABLE.name()), "0");
            }
            if (attrs.isSymbolicLink() || attrs.isOther()) {
                continue;
            }
            String fileName = child.getFileName().toString();
            if (attrs.isDirectory()) {
                if (!DEFAULT_SKIPPED_DIRS.contains(fileName) && !isExcluded(child, projectRoot, excludes)) {
                    walkDirectory(child, projectRoot, languages, excludes, found, depth + 1);
                    if (found.size() > TestFileSet.MAX_FILES) {
                        return;
                    }
                }
            } else if (attrs.isRegularFile()) {
                SourceScanLanguage lang = detectLanguageForWalkedFile(fileName, languages);
                if (lang != null && !isExcluded(child, projectRoot, excludes)) {
                    found.putIfAbsent(child.toAbsolutePath().normalize(), lang);
                    if (found.size() > TestFileSet.MAX_FILES) {
                        return;
                    }
                }
            }
        }
    }

    private static SourceScanLanguage detectLanguageForExplicitFile(Path path, Set<SourceScanLanguage> allowed) {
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

    private static SourceScanLanguage detectLanguageForWalkedFile(String fileName, Set<SourceScanLanguage> allowed) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".java")) {
            return allowed.contains(SourceScanLanguage.JAVA) ? SourceScanLanguage.JAVA : null;
        }
        if (lower.endsWith(".py") && (lower.startsWith("test_") || lower.endsWith("_test.py"))) {
            return allowed.contains(SourceScanLanguage.PYTHON) ? SourceScanLanguage.PYTHON : null;
        }
        for (String ext : JS_EXTENSIONS) {
            if (lower.endsWith(".test" + ext) || lower.endsWith(".spec" + ext)
                    || lower.endsWith("_test" + ext) || lower.endsWith("-test" + ext)
                    || ((lower.startsWith("test_") || lower.startsWith("test-")) && lower.endsWith(ext))) {
                return allowed.contains(SourceScanLanguage.JS) ? SourceScanLanguage.JS : null;
            }
        }
        return null;
    }

    private static boolean isExcluded(Path path, Path projectRoot, List<PathMatcher> excludes) {
        if (excludes.isEmpty()) {
            return false;
        }
        Path normalized = path.toAbsolutePath().normalize();
        Path rel = normalized.startsWith(projectRoot) ? projectRoot.relativize(normalized) : normalized.getFileName();
        for (PathMatcher matcher : excludes) {
            if (matcher.matches(rel) || matcher.matches(normalized.getFileName())) {
                return true;
            }
        }
        return false;
    }

    private static Set<SourceScanLanguage> parseLanguages(String raw) {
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

    private static List<PathMatcher> parseExcludes(List<String> rawValues) {
        if (rawValues == null || rawValues.isEmpty()) {
            return List.of();
        }
        List<PathMatcher> matchers = new ArrayList<>();
        for (String raw : rawValues) {
            if (raw == null || raw.isBlank()) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            try {
                matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + raw.strip().replace('\\', '/')));
            } catch (IllegalArgumentException invalid) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid);
            }
        }
        return List.copyOf(matchers);
    }

    private static Path resolveRoot(String rawRoot) {
        if (rawRoot == null) {
            return Path.of("").toAbsolutePath().normalize();
        }
        Path root = checkedSafeInputPath(rawRoot, ErrorCode.INVALID_OPTION_VALUE);
        try {
            BasicFileAttributes attrs = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || attrs.isOther() || !attrs.isDirectory()) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        } catch (IOException missing) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, missing);
        }
        return root;
    }

    private static Path checkedSafeInputPath(String raw, ErrorCode code) {
        rejectUnsafeRawPath(raw, code);
        Path p;
        try {
            p = Path.of(raw).toAbsolutePath().normalize();
        } catch (InvalidPathException invalid) {
            throw new UsageException(code, invalid, raw);
        }
        rejectNormalizedUncOrReserved(p, raw, code);
        Path parent = p.getParent();
        if (parent != null) {
            rejectLinksAlongAncestors(parent, raw, code, true);
        }
        return p;
    }

    private static Path checkedOidcTokenFile(String raw) {
        rejectUnsafeRawPath(raw, ErrorCode.INVALID_OPTION_VALUE);
        Path p;
        try {
            p = Path.of(raw).toAbsolutePath().normalize();
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid, raw);
        }
        rejectNormalizedUncOrReserved(p, raw, ErrorCode.INVALID_OPTION_VALUE);
        Path parent = p.getParent();
        if (parent != null) {
            rejectLinksAlongAncestors(parent, raw, ErrorCode.INVALID_OPTION_VALUE, false);
        }
        try {
            BasicFileAttributes attrs = readNoFollowOrNull(p);
            if (attrs != null && (attrs.isSymbolicLink() || attrs.isOther() || !attrs.isRegularFile())) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, raw);
            }
        } catch (IOException unreadable) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, unreadable, raw);
        }
        return p;
    }

    private static Path checkedOutTarget(String raw) {
        rejectUnsafeRawPath(raw, ErrorCode.TESTS_OUT_INVALID);
        Path target;
        try {
            target = Path.of(raw).toAbsolutePath().normalize();
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, invalid, raw);
        }
        rejectNormalizedUncOrReserved(target, raw, ErrorCode.TESTS_OUT_INVALID);
        Path parent = target.getParent();
        if (parent == null) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, raw);
        }
        rejectLinksAlongAncestors(parent, raw, ErrorCode.TESTS_OUT_INVALID, true);
        try {
            if (readNoFollowOrNull(target) != null) {
                throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
            }
        } catch (IOException unreadable) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, unreadable, raw);
        }
        return target;
    }

    private static void rejectLinksAlongAncestors(Path directory, String raw, ErrorCode code, boolean requireExisting) {
        Path current = directory.getRoot();
        for (Path segment : directory) {
            current = current == null ? segment : current.resolve(segment);
            BasicFileAttributes attrs;
            try {
                attrs = readNoFollowOrNull(current);
            } catch (IOException unreadable) {
                throw new UsageException(code, unreadable, raw);
            }
            if (attrs == null) {
                if (requireExisting) {
                    throw new UsageException(code, raw);
                }
                continue;
            }
            if (attrs.isSymbolicLink() || attrs.isOther() || !attrs.isDirectory()) {
                throw new UsageException(code, raw);
            }
        }
    }

    private static BasicFileAttributes readNoFollowOrNull(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private static void rejectUnsafeRawPath(String raw, ErrorCode code) {
        if (raw == null || raw.isBlank() || raw.indexOf('\0') >= 0) {
            throw new UsageException(code, String.valueOf(raw));
        }
        String trimmed = raw.strip();
        if (isUncOrDevicePrefix(raw) || isUncOrDevicePrefix(trimmed)) {
            throw new UsageException(code, raw);
        }
        if (isDriveRelativePath(raw) || isDriveRelativePath(trimmed)) {
            throw new UsageException(code, raw);
        }
        for (String segment : raw.split("[\\\\/]+")) {
            if (!segment.isEmpty() && isReservedWindowsName(segment)) {
                throw new UsageException(code, raw);
            }
        }
    }

    private static boolean isUncOrDevicePrefix(String raw) {
        if (raw.length() < 2) {
            return false;
        }
        char c0 = raw.charAt(0);
        char c1 = raw.charAt(1);
        return (c0 == '\\' || c0 == '/') && (c1 == '\\' || c1 == '/');
    }

    static boolean isDriveRelativePath(String raw) {
        if (raw.length() < 2 || raw.charAt(1) != ':') {
            return false;
        }
        int lower = raw.charAt(0) | 0x20;
        if (lower < 'a' || lower > 'z') {
            return false;
        }
        return raw.length() == 2 || (raw.charAt(2) != '\\' && raw.charAt(2) != '/');
    }

    static boolean isReservedWindowsName(String segment) {
        String trimmed = segment;
        while (trimmed.endsWith(".") || trimmed.endsWith(" ")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        int dot = trimmed.indexOf('.');
        String base = dot >= 0 ? trimmed.substring(0, dot) : trimmed;
        while (base.endsWith(" ") || base.endsWith(".")) {
            base = base.substring(0, base.length() - 1);
        }
        return RESERVED_WINDOWS_NAMES.contains(base.toUpperCase(Locale.ROOT));
    }

    private static void rejectNormalizedUncOrReserved(Path normalized, String raw, ErrorCode code) {
        Path root = normalized.getRoot();
        if (root != null) {
            String rootText = root.toString();
            if (rootText.startsWith("\\\\") || rootText.startsWith("//")) {
                throw new UsageException(code, raw);
            }
        }
        for (Path segment : normalized) {
            if (isReservedWindowsName(segment.toString())) {
                throw new UsageException(code, raw);
            }
        }
    }

    private static String relativize(Path file, Path projectRoot) {
        Path normFile = file.toAbsolutePath().normalize();
        if (normFile.startsWith(projectRoot)) {
            return projectRoot.relativize(normFile).toString().replace('\\', '/');
        }
        return normFile.getFileName().toString();
    }

    private static void writeManifest(Path target, List<CaseLine> cases) {
        try {
            rejectLinksAlongAncestors(target.getParent(), target.toString(), ErrorCode.TESTS_OUT_INVALID, true);
            if (readNoFollowOrNull(target) != null) {
                throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
            }
            try (TemporaryFile temp = new TemporaryFile(
                    Files.createTempFile(target.getParent(), ".veridger-scan-", ".part"))) {
                Path temporary = temp.path();
                try (BufferedWriter out = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    TestNdjsonWriter writer = new TestNdjsonWriter(out);
                    writer.write(new TestRecord.Header(TOOL, ProductVersion.current().text(), 1));
                    for (CaseLine line : cases) {
                        writer.write(line);
                    }
                }
                rejectLinksAlongAncestors(target.getParent(), target.toString(), ErrorCode.TESTS_OUT_INVALID, true);
                if (readNoFollowOrNull(target) != null) {
                    throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
                }
                Files.move(temporary, target);
                temp.moved();
            }
        } catch (IOException failed) {
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, failed, target.toString(),
                    failed.getClass().getSimpleName());
        }
    }

    private static void reject(ApplicationArguments arguments, String... forbidden) {
        for (String name : forbidden) {
            if (arguments.containsOption(name)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException failed) {
            LOG.debug("Failed to delete temporary scan file {}: {}", path, failed.toString());
        }
    }

    private record ScanOutcome(int filesScanned, int skippedLargeFiles, List<CaseLine> cases,
            Map<SourceScanLanguage, Integer> byLanguage) {

        Summary toSummary(Path out) {
            int disabled = 0;
            for (CaseLine c : cases) {
                if (c.disabled()) {
                    disabled++;
                }
            }
            Map<String, Integer> langCounts = new LinkedHashMap<>();
            for (SourceScanLanguage lang : SourceScanLanguage.values()) {
                int count = byLanguage.getOrDefault(lang, 0);
                if (count > 0) {
                    langCounts.put(lang.token(), count);
                }
            }
            List<String> firstKeys = cases.stream().limit(PREVIEW_KEYS).map(c -> c.key().value()).toList();
            return new Summary(filesScanned, skippedLargeFiles, cases.size(), disabled, langCounts, firstKeys,
                    out == null ? null : out.toString());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int files, int skippedLargeFiles, int cases, int disabled, Map<String, Integer> byLanguage,
            List<String> firstKeys, String out) {
    }
}
