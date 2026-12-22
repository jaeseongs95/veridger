// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.TestKindMap;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestNdjsonWriter;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.CiUploadClient;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.value.TestCaseText;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PrivateTemp;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-scan <path>... [--root=<dir>] [--out=<file>] [--lang=java,js,python] [--framework=<name>]
 * [--exclude=<glob>...] [--ci --project=<id> [--milestone=<name>|--milestone-id=<id>] [--oidc]
 * [--oidc-token-file=<file>] [--url=<server>] --operation-key=<key>]}: zero-compile, zero-execution static source analyzer
 * that extracts test cases from Java (JUnit 5/4, TestNG, {@code @VeridgerCase}), JS/TS (Jest, Vitest, {@code node:test},
 * {@code veridgerCase}), and Python (pytest, {@code unittest}, {@code @veridger_case}) source trees into a Veridger
 * test manifest v2 NDJSON file, optionally syncing directly via CI credentials ({@code --ci}).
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
    static final String OPERATION_KEY = "operation-key";

    static final String TOOL = "ledger-cli tests-scan";
    static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    /** How long the discoverer of one language may run over all its files. */
    static final java.time.Duration DISCOVERY_TIME = java.time.Duration.ofMinutes(5);
    static final int MAX_WALK_DEPTH = 64;
    private static final int PREVIEW_KEYS = 5;
    private static final List<String> CI_ONLY_OPTIONS = List.of(
            PROJECT, MILESTONE, MILESTONE_ID, OIDC, OIDC_TOKEN_FILE, URL, OPERATION_KEY);
    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private static final Set<String> DEFAULT_SKIPPED_DIRS = Set.of(
            ".git", "node_modules", "build", "target", "dist", "out", "coverage",
            ".venv", "venv", "__pycache__", ".tox", ".pytest_cache", ".gradle",
            ".idea", ".next", ".nuxt", ".mypy_cache");

    private static final List<String> JS_EXTENSIONS = List.of(
            ".js", ".ts", ".jsx", ".tsx", ".mjs", ".cjs", ".mts", ".cts");

    private final CiUploadClient ciClient;
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;
    private final int maxFiles;
    private final int maxCases;
    private final LanguageDiscovery discovery;
    private final DirectoryLister lister;

    /** Lists the entries of one folder; the stream is closed by the caller (the tests count the folders open at once). */
    @FunctionalInterface
    interface DirectoryLister {
        Stream<Path> list(Path directory) throws IOException;
    }

    @org.springframework.beans.factory.annotation.Autowired
    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages) {
        this(ciClient, json, output, messages, TestFileSet.MAX_FILES, IngestLimits.MAX_CASES);
    }

    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages,
            int maxFiles, int maxCases) {
        this(ciClient, json, output, messages, maxFiles, maxCases, new LanguageDiscovery(DISCOVERY_TIME), Files::list);
    }

    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages,
            int maxFiles, int maxCases, LanguageDiscovery discovery, DirectoryLister lister) {
        this.discovery = discovery;
        this.lister = lister;
        this.ciClient = ciClient;
        this.json = json;
        this.output = output;
        this.messages = messages;
        this.maxFiles = maxFiles;
        this.maxCases = maxCases;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_SCAN;
    }

    @Override
    public Set<String> options() {
        return Set.of(ROOT, OUT, LANG, FRAMEWORK, EXCLUDE, CI, PROJECT, MILESTONE, MILESTONE_ID,
                OIDC, OIDC_TOKEN_FILE, URL, OPERATION_KEY);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        boolean ci = CliOptions.flag(arguments, CI);
        if (!ci) {
            rejectCiOptions(arguments);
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
        String operationKey = null;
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
            operationKey = CiUploadClient.operationKey(CliOptions.required(arguments, OPERATION_KEY));
        }

        TestKindMap kinds;
        try {
            kinds = TestKindMap.load(projectRoot);
        } catch (IllegalStateException refused) {
            throw new UsageException(ErrorCode.TESTS_KIND_MAP_INVALID, refused, refused.getMessage());
        }
        ScanOutcome scanned = scanInputs(operands, projectRoot, languages, excludes, framework, kinds);

        if (ci) {
            if (scanned.cases.isEmpty()) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, operands.getFirst(),
                        messages.get(TestsConvertCommand.problemKey(IngestProblem.NO_CASES)), "0");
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
                        TestIngestFormat.MANIFEST_NDJSON.name(), Objects.requireNonNull(projectId), milestone,
                        milestoneId, null, null, true, oidc, oidcTokenFile, url, Objects.requireNonNull(operationKey)));
                output.info(response);
            } catch (IOException io) {
                // only the private temporary folder throws here: a manifest written to --out reports its own failure
                throw new FailureException(ErrorCode.TESTS_OUT_FAILED, io, "temp", io.getClass().getSimpleName());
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
            List<PathMatcher> excludes, @Nullable String frameworkOverride, TestKindMap kinds) {
        List<FileToScan> files = collectSourceFiles(operands, projectRoot, languages, excludes);
        if (files.isEmpty()) {
            throw new UsageException(ErrorCode.TESTS_NO_FILES, String.join(", ", operands));
        }

        Map<String, CaseLine> byKey = new LinkedHashMap<>();
        Map<SourceScanLanguage, Integer> byLanguage = new EnumMap<>(SourceScanLanguage.class);
        Map<SourceScanLanguage, List<Path>> delegated = new EnumMap<>(SourceScanLanguage.class);
        int skippedLargeFiles = 0;

        for (FileToScan item : files) {
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(item.path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unreadable) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, item.path.toString(),
                        messages.get(TestsConvertCommand.problemKey(IngestProblem.UNREADABLE)), "0");
            }
            if (PathGuards.isLinkOrReparse(attrs) || !attrs.isRegularFile()) {
                continue;
            }
            if (attrs.size() > MAX_FILE_BYTES) {
                skippedLargeFiles++;
                continue;
            }
            if (item.language != SourceScanLanguage.JAVA) {
                // JS/TS and Python are read by the parsers of their own languages (LanguageDiscovery).
                delegated.computeIfAbsent(item.language, ignored -> new ArrayList<>()).add(item.path);
                continue;
            }
            String source;
            try {
                source = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(PathGuards.readPlainFile(item.path, MAX_FILE_BYTES))).toString();
            } catch (CharacterCodingException notUtf8) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, notUtf8, item.path.toString(),
                        messages.get(TestsConvertCommand.problemKey(IngestProblem.BAD_ENCODING)), "0");
            } catch (IOException unreadable) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, item.path.toString(),
                        messages.get(TestsConvertCommand.problemKey(IngestProblem.UNREADABLE)), "0");
            }
            for (ScannedTestCase raw : JavaSourceTestScanner.scan(source, relativize(item.path, projectRoot))) {
                CaseLine line;
                try {
                    line = raw.toCaseLine(frameworkOverride, kinds, byKey.size() + 2L);
                } catch (ValidationException | IllegalArgumentException invalid) {
                    throw new FailureException(ErrorCode.TESTS_FILE_INVALID, invalid, item.path.toString(),
                            messages.get(TestsConvertCommand.problemKey(IngestProblem.BAD_KEY)), "0");
                }
                merge(byKey, byLanguage, line, SourceScanLanguage.JAVA, item.path);
            }
        }
        for (Map.Entry<SourceScanLanguage, List<Path>> group : delegated.entrySet()) {
            for (CaseLine line : discovery.discover(group.getKey(), group.getValue(), projectRoot, frameworkOverride)) {
                merge(byKey, byLanguage, line, group.getKey(), projectRoot);
            }
        }
        return new ScanOutcome(files.size(), skippedLargeFiles, List.copyOf(byKey.values()), byLanguage);
    }

    /** Adds one case; a second case with the same test_ref merges its tags and keeps disabled=true. */
    private void merge(Map<String, CaseLine> byKey, Map<SourceScanLanguage, Integer> byLanguage, CaseLine line,
            SourceScanLanguage language, Path source) {
        String refKey = line.testRef().value();
        CaseLine existing = byKey.get(refKey);
        if (existing == null) {
            if (byKey.size() >= maxCases) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, source.toString(),
                        messages.get(TestsConvertCommand.problemKey(IngestProblem.TOO_MANY_CASES)), "0");
            }
            byKey.put(refKey, line);
            byLanguage.merge(language, 1, Integer::sum);
            return;
        }
        List<String> known = Objects.requireNonNullElse(existing.tags(), List.of());
        Set<String> mergedTags = new TreeSet<>(known);
        mergedTags.addAll(Objects.requireNonNullElse(line.tags(), List.of()));
        boolean disabled = existing.disabled() || line.disabled();
        if (disabled == existing.disabled() && mergedTags.size() == known.size()) {
            return;
        }
        List<String> validatedTags;
        try {
            validatedTags = mergedTags.isEmpty() ? existing.tags() : TestCaseText.tags("tags", new ArrayList<>(mergedTags));
        } catch (ValidationException invalid) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, invalid, source.toString(),
                    messages.get(TestsConvertCommand.problemKey(IngestProblem.BAD_FIELD)), "0");
        }
        byKey.put(refKey, new CaseLine(existing.caseKind(), existing.testRef(), existing.title(), existing.purpose(),
                existing.preconditions(), existing.steps(), existing.expectedResult(), existing.priority(),
                existing.framework(), existing.path(), validatedTags, disabled, existing.line()));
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
            if (PathGuards.isLinkOrReparse(attrs)) {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, rawOperand);
            }
            if (attrs.isRegularFile()) {
                SourceScanLanguage lang = detectLanguageForExplicitFile(path, languages);
                if (lang != null && passesExcludes(path, projectRoot, excludes)) {
                    found.putIfAbsent(path, lang);
                }
            } else if (attrs.isDirectory()) {
                walkDirectory(path, projectRoot, languages, excludes, found, 0);
            } else {
                throw new UsageException(ErrorCode.TESTS_NO_FILES, rawOperand);
            }
            if (found.size() > maxFiles) {
                throw new UsageException(ErrorCode.TESTS_TOO_MANY_FILES, Integer.toString(maxFiles));
            }
        }
        List<FileToScan> ordered = new ArrayList<>(found.size());
        found.entrySet().stream()
                .sorted(Comparator.comparing(e -> e.getKey().toString()))
                .forEach(e -> ordered.add(new FileToScan(e.getKey(), e.getValue())));
        return ordered;
    }

    /**
     * Walks one folder. Its entries are listed and the listing is closed before any subfolder is entered, so a walk holds one
     * open folder at a time however deep it goes.
     */
    private void walkDirectory(Path dir, Path projectRoot, Set<SourceScanLanguage> languages,
            List<PathMatcher> excludes, Map<Path, SourceScanLanguage> found, int depth) {
        if (depth > MAX_WALK_DEPTH) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, dir.toString(),
                    messages.get(TestsConvertCommand.problemKey(IngestProblem.UNREADABLE)), "0");
        }
        for (Path child : sortedEntries(dir)) {
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unreadable) {
                throw unreadableFolder(dir, unreadable);
            }
            if (PathGuards.isLinkOrReparse(attrs)) {
                continue;
            }
            String fileName = child.getFileName().toString();
            if (attrs.isDirectory()) {
                if (!DEFAULT_SKIPPED_DIRS.contains(fileName) && passesExcludes(child, projectRoot, excludes)) {
                    walkDirectory(child, projectRoot, languages, excludes, found, depth + 1);
                    if (found.size() > maxFiles) {
                        return;
                    }
                }
            } else if (attrs.isRegularFile()) {
                SourceScanLanguage lang = detectLanguageForWalkedFile(fileName, languages);
                if (lang != null && passesExcludes(child, projectRoot, excludes)) {
                    found.putIfAbsent(child.toAbsolutePath().normalize(), lang);
                    if (found.size() > maxFiles) {
                        return;
                    }
                }
            }
        }
    }

    /** The entries of {@code dir} by name; the listing is closed when this returns. */
    private List<Path> sortedEntries(Path dir) {
        try (Stream<Path> stream = lister.list(dir)) {
            return stream.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        } catch (IOException unreadable) {
            throw unreadableFolder(dir, unreadable);
        }
    }

    private FailureException unreadableFolder(Path dir, IOException unreadable) {
        return new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, dir.toString(),
                messages.get(TestsConvertCommand.problemKey(IngestProblem.UNREADABLE)), "0");
    }

    private static @Nullable SourceScanLanguage detectLanguageForExplicitFile(Path path, Set<SourceScanLanguage> allowed) {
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

    private static @Nullable SourceScanLanguage detectLanguageForWalkedFile(String fileName, Set<SourceScanLanguage> allowed) {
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

    private static boolean passesExcludes(Path path, Path projectRoot, List<PathMatcher> excludes) {
        if (excludes.isEmpty()) {
            return true;
        }
        Path normalized = path.toAbsolutePath().normalize();
        Path rel = normalized.startsWith(projectRoot) ? projectRoot.relativize(normalized) : normalized.getFileName();
        for (PathMatcher matcher : excludes) {
            if (matcher.matches(rel) || matcher.matches(normalized.getFileName())) {
                return false;
            }
        }
        return true;
    }

    private static Set<SourceScanLanguage> parseLanguages(@Nullable String raw) {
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

    private static List<PathMatcher> parseExcludes(@Nullable List<@Nullable String> rawValues) {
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

    private static Path resolveRoot(@Nullable String rawRoot) {
        if (rawRoot == null) {
            return Path.of("").toAbsolutePath().normalize();
        }
        Path root = checkedSafeInputPath(rawRoot, ErrorCode.INVALID_OPTION_VALUE);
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

    private static Path normalizeSafePath(String raw, ErrorCode code) {
        try {
            return PathGuards.userPath(raw).toAbsolutePath();
        } catch (InvalidPathException refused) {
            throw new UsageException(code, refused, raw);
        }
    }

    private static Path checkedSafeInputPath(String raw, ErrorCode code) {
        Path p = normalizeSafePath(raw, code);
        Path parent = p.getParent();
        if (parent != null) {
            rejectLinksAlongAncestors(parent, raw, code, true);
        }
        return p;
    }

    static Path checkedOidcTokenFile(String raw) {
        Path p = normalizeSafePath(raw, ErrorCode.INVALID_OPTION_VALUE);
        Path parent = p.getParent();
        if (parent != null) {
            rejectLinksAlongAncestors(parent, raw, ErrorCode.INVALID_OPTION_VALUE, false);
        }
        try {
            // a link is refused by the shared check; what is there must be a plain file
            Optional<BasicFileAttributes> attrs = PathGuards.readPlainIfPresent(p);
            if (attrs.isPresent() && !attrs.orElseThrow().isRegularFile()) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, raw);
            }
        } catch (IOException unreadable) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, unreadable, raw);
        }
        return p;
    }

    static Path checkedOutTarget(String raw) {
        Path target = normalizeSafePath(raw, ErrorCode.TESTS_OUT_INVALID);
        Path parent = target.getParent();
        if (parent == null) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, raw);
        }
        rejectLinksAlongAncestors(parent, raw, ErrorCode.TESTS_OUT_INVALID, true);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
        }
        return target;
    }

    private static void rejectLinksAlongAncestors(Path directory, String raw, ErrorCode code, boolean requireExisting) {
        try {
            PathGuards.requirePlainDirectories(directory, requireExisting);
        } catch (IOException refused) {
            throw new UsageException(code, refused, raw);
        }
    }

    private static String relativize(Path file, Path projectRoot) {
        Path normFile = file.toAbsolutePath().normalize();
        if (normFile.startsWith(projectRoot)) {
            return projectRoot.relativize(normFile).toString().replace('\\', '/');
        }
        return normFile.getFileName().toString();
    }

    static void writeManifest(Path target, List<CaseLine> cases) {
        writeRecords(target, TOOL, cases);
    }

    /**
     * Writes a header of {@code tool} and the lines to a new file that gets the name {@code target} when it is complete, so a
     * failure leaves nothing behind. Something that has the name already is never replaced.
     */
    static void writeRecords(Path target, String tool, List<? extends TestRecord> lines) {
        try {
            assertOutTargetClear(target);
            try (PinnedDirectory folder = PinnedDirectory.open(target.getParent())) {
                folder.writeAtomic(target.getFileName().toString(),
                        NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING), out -> {
                            // the encoder refuses text that is not valid instead of replacing it; the stream belongs to the folder
                            Writer text = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8.newEncoder()));
                            TestNdjsonWriter writer = new TestNdjsonWriter(text);
                            writer.write(new TestRecord.Header(tool, ProductVersion.current().text(), 1));
                            for (TestRecord line : lines) {
                                writer.write(line);
                            }
                            text.flush();
                            assertOutTargetClear(target);
                        });
            }
        } catch (IOException failed) {
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, failed, target.toString(),
                    failed.getClass().getSimpleName());
        }
    }

    static void assertOutTargetClear(Path target) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            rejectLinksAlongAncestors(parent, target.toString(), ErrorCode.TESTS_OUT_INVALID, false);
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
        }
    }

    private static void rejectCiOptions(ApplicationArguments arguments) {
        for (String name : CI_ONLY_OPTIONS) {
            if (arguments.containsOption(name)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }
    }

    static void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException failed) {
            // the scan itself is done; the private temporary file stays behind, and the log says why
            LOG.warn("The temporary scan file {} could not be deleted.", path, failed);
        }
    }

    private record ScanOutcome(int filesScanned, int skippedLargeFiles, List<CaseLine> cases,
            Map<SourceScanLanguage, Integer> byLanguage) {

        Summary toSummary(@Nullable Path out) {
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
            List<String> firstTestRefs = cases.stream().limit(PREVIEW_KEYS).map(c -> c.testRef().value()).toList();
            return new Summary(filesScanned, skippedLargeFiles, cases.size(), disabled, langCounts, firstTestRefs,
                    out == null ? null : out.toString());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int files, int skippedLargeFiles, int cases, int disabled, Map<String, Integer> byLanguage,
                   List<String> firstTestRefs, @Nullable String out) {
    }
}
