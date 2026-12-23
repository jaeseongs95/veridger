// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.TestCollection;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestNdjsonWriter;
import org.veridger.application.tests.ingest.TestNames;
import org.veridger.application.tests.ingest.TestRecord.TestLine;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliPaths;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.CiUploadClient;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PrivateTemp;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-scan <path>... [--root=<dir>] [--out=<file>] [--suite=<name>] [--unnumbered] [--lang=java,js,python]
 * [--framework=<name>] [--exclude=<glob>...] [--ci --project=<id> [--milestone=<name>|--milestone-id=<id>] [--oidc]
 * [--oidc-token-file=<file>] [--url=<server>] --operation-key=<key>]}: reads the tests of Java (JUnit 5/4, TestNG), JS/TS
 * (Jest, Vitest, {@code node:test}) and Python (pytest, {@code unittest}) sources without compiling or running them, each with
 * its kind and the numbers of the test cases it checks, and writes them as a Veridger test manifest v3, or sends that to a
 * server with the credentials of a CI run ({@code --ci}). {@code --unnumbered} lists the tests that have no number yet.
 *
 * <p>Everything that is wrong with what the sources declare, in all languages, is told at once, and then nothing is written.
 */
@Component
public class TestsScanCommand implements Command {

    private static final Logger LOG = LoggerFactory.getLogger(TestsScanCommand.class);

    static final String OUT = "out";
    static final String FRAMEWORK = "framework";
    static final String SUITE = "suite";
    static final String UNNUMBERED = "unnumbered";
    static final String CI = "ci";
    static final String PROJECT = "project";
    static final String MILESTONE = "milestone";
    static final String MILESTONE_ID = "milestone-id";
    static final String OIDC = "oidc";
    static final String OIDC_TOKEN_FILE = "oidc-token-file";
    static final String URL = "url";
    static final String OPERATION_KEY = "operation-key";

    static final String TOOL = "ledger-cli tests-scan";
    /** How long the discoverer of one language may run over all its files. */
    static final java.time.Duration DISCOVERY_TIME = java.time.Duration.ofMinutes(5);
    private static final int PREVIEW_TESTS = 5;
    private static final List<String> CI_ONLY_OPTIONS = List.of(
            PROJECT, MILESTONE, MILESTONE_ID, OIDC, OIDC_TOKEN_FILE, URL, OPERATION_KEY);
    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private final CiUploadClient ciClient;
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;
    private final int maxCases;
    private final LanguageDiscovery discovery;
    private final SourceFiles sources;

    @org.springframework.beans.factory.annotation.Autowired
    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages) {
        this(ciClient, json, output, messages, TestFileSet.MAX_FILES, IngestLimits.MAX_CASES);
    }

    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages,
            int maxFiles, int maxCases) {
        this(ciClient, json, output, messages, maxFiles, maxCases, new LanguageDiscovery(DISCOVERY_TIME), Files::list);
    }

    TestsScanCommand(CiUploadClient ciClient, JsonMapper json, CliOutput output, CliMessages messages,
            int maxFiles, int maxCases, LanguageDiscovery discovery, SourceFiles.DirectoryLister lister) {
        this.discovery = discovery;
        this.sources = new SourceFiles(messages, maxFiles, lister);
        this.ciClient = ciClient;
        this.json = json;
        this.output = output;
        this.messages = messages;
        this.maxCases = maxCases;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_SCAN;
    }

    @Override
    public Set<String> options() {
        return Set.of(SourceFiles.ROOT_OPTION, OUT, SourceFiles.LANG, FRAMEWORK, SourceFiles.EXCLUDE, SUITE, UNNUMBERED, CI, PROJECT,
                MILESTONE, MILESTONE_ID, OIDC, OIDC_TOKEN_FILE, URL, OPERATION_KEY);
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
        boolean unnumbered = CliOptions.flag(arguments, UNNUMBERED);
        if (unnumbered && (ci || arguments.containsOption(OUT))) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        String suite = label(arguments, SUITE);

        String framework = CliOptions.valueOrNull(arguments, FRAMEWORK);
        if (framework != null && !FRAMEWORK_NAME.matcher(framework).matches()) {
            throw new UsageException(ErrorCode.TESTS_FRAMEWORK_INVALID, framework);
        }
        Path projectRoot = SourceFiles.root(arguments);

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

        ScanOutcome scanned = scan(sources.find(operands, projectRoot, arguments), projectRoot, framework);

        if (unnumbered) {
            output.info(json.writeValueAsString(scanned.toUnnumbered()));
            return;
        }
        if (target == null && !ci) {
            output.info(json.writeValueAsString(scanned.toSummary(null, null)));
            return;
        }
        if (scanned.tests.isEmpty()) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, operands.getFirst(),
                    messages.get(TestsConvertCommand.problemKey(IngestProblem.NO_CASES)), "0");
        }
        String writtenSuite = suite == null ? scanned.onlyFramework() : suite;

        if (ci) {
            Path tempDir = null;
            Path tempFile = null;
            try {
                Path uploadFile;
                if (target != null) {
                    writeManifest(target, writtenSuite, scanned.tests);
                    uploadFile = target;
                } else {
                    tempDir = PrivateTemp.directory("veridger-scan-");
                    tempFile = tempDir.resolve("manifest.ndjson");
                    writeManifest(tempFile, writtenSuite, scanned.tests);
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

        writeManifest(Objects.requireNonNull(target), writtenSuite, scanned.tests);
        output.info(json.writeValueAsString(scanned.toSummary(writtenSuite, target)));
    }

    /** The name that {@code option} gives a suite or a variant, or null when it is not given. */
    static @Nullable String label(ApplicationArguments arguments, String option) {
        String name = CliOptions.valueOrNull(arguments, option);
        if (name != null && !TestNames.isLabel(name)) {
            throw new UsageException(ErrorCode.TESTS_SUITE_INVALID, "--" + option, name);
        }
        return name;
    }

    private ScanOutcome scan(SourceFiles.Found found, Path projectRoot, @Nullable String framework) {
        List<JavaSourceFile> javaFiles = new ArrayList<>();
        Map<SourceScanLanguage, List<Path>> delegated = new EnumMap<>(SourceScanLanguage.class);
        for (SourceFiles.SourceFile file : found.files()) {
            if (file.language() == SourceScanLanguage.JAVA) {
                javaFiles.add(JavaSourceFile.parse(sources.text(file.path()), SourceFiles.relativize(file.path(), projectRoot)));
            } else {
                // JS/TS and Python are read by the parsers of their own languages (LanguageDiscovery).
                delegated.computeIfAbsent(file.language(), ignored -> new ArrayList<>()).add(file.path());
            }
        }
        return collect(javaFiles, delegated, projectRoot, framework,
                new ScanCounts(found.files().size() + found.tooLarge(), found.tooLarge()));
    }

    /** Puts the tests of all languages together, so that a number on two tests is found whatever they are written in. */
    private ScanOutcome collect(List<JavaSourceFile> javaFiles, Map<SourceScanLanguage, List<Path>> delegated, Path projectRoot,
            @Nullable String framework, ScanCounts counts) {
        TestCollection collection = new TestCollection(maxCases);
        List<String> refusals = new ArrayList<>();
        Map<SourceScanLanguage, Integer> byLanguage = new EnumMap<>(SourceScanLanguage.class);
        JavaTestFinder java = new JavaTestFinder(javaFiles);
        try {
            java.addTo(collection, framework);
            int known = collection.tests().size();
            byLanguage.put(SourceScanLanguage.JAVA, known);
            for (Map.Entry<SourceScanLanguage, List<Path>> group : delegated.entrySet()) {
                LanguageDiscovery.Discovery found = discovery.discover(group.getKey(), group.getValue(), projectRoot, framework);
                if (found.refusal() != null) {
                    refusals.add(found.refusal());
                }
                for (TestLine test : found.tests()) {
                    collection.add(new TestEntry(test.name(), test.caseKind(), test.caseIds(), test.framework(), test.path(),
                            test.disabled()));
                }
                byLanguage.put(group.getKey(), collection.tests().size() - known);
                known = collection.tests().size();
            }
        } catch (IllegalStateException tooMany) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, tooMany, projectRoot.toString(),
                    messages.get(TestsConvertCommand.problemKey(IngestProblem.TOO_MANY_CASES)), "0");
        }
        refusals.addAll(0, collection.problems(true).stream().map(problem -> "- " + problem).toList());
        if (!refusals.isEmpty()) {
            throw new FailureException(ErrorCode.TESTS_DECLARATIONS_REFUSED, String.join("\n", refusals));
        }
        Map<String, String> displayNames = new HashMap<>();
        for (JavaTestFinder.JavaTest test : java.tests()) {
            String displayName = test.displayName();
            if (displayName != null) {
                displayNames.put(TestNames.clean(test.name()), TestNames.clean(displayName));
            }
        }
        return new ScanOutcome(counts, collection.tests(), byLanguage, displayNames);
    }

    static Path checkedOidcTokenFile(String raw) {
        Path p = CliPaths.given(raw, ErrorCode.INVALID_OPTION_VALUE);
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
        Path target = CliPaths.given(raw, ErrorCode.TESTS_OUT_INVALID);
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

    static void writeManifest(Path target, String suite, List<TestEntry> tests) {
        List<TestLine> lines = new ArrayList<>(tests.size());
        for (TestEntry test : tests) {
            lines.add(new TestLine(test.name(), Objects.requireNonNull(test.caseKind(), "a test without a kind is refused before"),
                    test.caseIds(), test.framework(), test.path(), test.disabled(), lines.size() + 2L));
        }
        writeRecords(target, new TestRecord.Header(TOOL, ProductVersion.current().text(), suite, null, 1), lines);
    }

    /**
     * Writes the header and the lines to a new file that gets the name {@code target} when it is complete, so a
     * failure leaves nothing behind. Something that has the name already is never replaced.
     */
    static void writeRecords(Path target, TestRecord.Header header, List<? extends TestRecord> lines) {
        writeNew(target, out -> {
            // the encoder refuses text that is not valid instead of replacing it; the stream belongs to the folder
            Writer text = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8.newEncoder()));
            TestNdjsonWriter writer = new TestNdjsonWriter(text);
            writer.write(header);
            for (TestRecord line : lines) {
                writer.write(line);
            }
            text.flush();
        });
    }

    /**
     * Writes {@code content} to a new file that gets the name {@code target} when it is complete, so a failure leaves nothing
     * behind. Something that has the name already is never replaced.
     */
    static void writeNew(Path target, PinnedDirectory.Content content) {
        try {
            assertOutTargetClear(target);
            try (PinnedDirectory folder = PinnedDirectory.open(target.getParent())) {
                folder.writeAtomic(target.getFileName().toString(),
                        NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING), out -> {
                            content.writeTo(out);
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

    /** The source files of a scan, and how many of them were too large to read. */
    private record ScanCounts(int files, int skippedLargeFiles) {
    }

    private record ScanOutcome(ScanCounts counts, List<TestEntry> tests, Map<SourceScanLanguage, Integer> byLanguage,
            Map<String, String> displayNames) {

        /** The framework of the tests, which names their suite when no other name is given. */
        String onlyFramework() {
            List<String> frameworks = tests.stream().map(TestEntry::framework).filter(Objects::nonNull).distinct().sorted()
                    .toList();
            if (frameworks.size() != 1 || !TestNames.isLabel(frameworks.getFirst())) {
                throw new UsageException(ErrorCode.TESTS_SUITE_REQUIRED, String.join(", ", frameworks));
            }
            return frameworks.getFirst();
        }

        private List<TestEntry> withoutNumber() {
            return tests.stream().filter(test -> test.caseIds().isEmpty()).toList();
        }

        Unnumbered toUnnumbered() {
            return new Unnumbered(counts.files, counts.skippedLargeFiles, tests.size(), withoutNumber().stream()
                    .map(test -> new UnnumberedTest(test.name(), displayNames.get(test.name()),
                            Objects.requireNonNull(test.caseKind(), "a test without a kind is refused before"), test.path()))
                    .toList());
        }

        Summary toSummary(@Nullable String suite, @Nullable Path out) {
            Map<String, Integer> langCounts = new LinkedHashMap<>();
            for (SourceScanLanguage lang : SourceScanLanguage.values()) {
                int count = byLanguage.getOrDefault(lang, 0);
                if (count > 0) {
                    langCounts.put(lang.token(), count);
                }
            }
            int cases = tests.stream().mapToInt(test -> test.caseIds().size()).sum();
            int disabled = (int) tests.stream().filter(TestEntry::disabled).count();
            List<String> firstTests = tests.stream().limit(PREVIEW_TESTS).map(TestEntry::name).toList();
            return new Summary(counts.files, counts.skippedLargeFiles, tests.size(), cases, withoutNumber().size(), disabled,
                    langCounts, suite, firstTests, out == null ? null : out.toString());
        }
    }

    /**
     * What a scan prints: how many source files, tests, test case numbers on them, tests without a number and disabled tests
     * there are, the names of the first tests, and the suite and the file when one was written.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int files, int skippedLargeFiles, int tests, int cases, int unnumbered, int disabled,
            Map<String, Integer> byLanguage, @Nullable String suite, List<String> firstTests, @Nullable String out) {
    }

    /** What {@code --unnumbered} prints: how many files and tests there are, and every test without a number. */
    record Unnumbered(int files, int skippedLargeFiles, int tests, List<UnnumberedTest> unnumbered) {
    }

    /** A test without a number, with all that a new test case can take from the source. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record UnnumberedTest(String name, @Nullable String displayName, String kind, @Nullable String path) {
    }
}
