// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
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
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.veridger.adapter.junit5.TestCollection;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.CiUploadClient;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PrivateTemp;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.TestNames;
import org.veridger.testformat.TestNdjsonWriter;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.TestRecord.TestLine;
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
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsScanCommand implements LedgerCommand {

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
    private static final int PREVIEW_TESTS = 5;
    private static final List<String> CI_ONLY_OPTIONS = List.of(
            PROJECT, MILESTONE, MILESTONE_ID, OIDC, OIDC_TOKEN_FILE, URL, OPERATION_KEY);
    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private final CiUploadClient ciClient;
    private final JsonMapper json;
    private final LanguageDiscovery discovery;
    private final SourceFiles sources;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_SCAN;
    }

    @Override
    public Set<String> options() {
        return Set.of(SourceFiles.ROOT_OPTION, OUT, SourceFiles.LANG, FRAMEWORK, SourceFiles.EXCLUDE, SUITE, UNNUMBERED, CI, PROJECT,
                MILESTONE, MILESTONE_ID, OIDC, OIDC_TOKEN_FILE, URL, OPERATION_KEY);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        boolean ci = CliOptions.flag(context, CI);
        if (!ci) {
            rejectCiOptions(context);
        }
        boolean unnumbered = CliOptions.flag(context, UNNUMBERED);
        if (unnumbered && (ci || CliOptions.given(context, OUT))) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        String suite = label(context, SUITE);

        String framework = CliOptions.valueOrNull(context, FRAMEWORK);
        if (framework != null && !FRAMEWORK_NAME.matcher(framework).matches()) {
            throw new UsageException(ClientErrorCode.TESTS_FRAMEWORK_INVALID, framework);
        }
        Path projectRoot = SourceFiles.root(call, context);

        String outOption = CliOptions.valueOrNull(context, OUT);
        Path target = outOption == null ? null : NewTarget.checked(call, outOption);

        String projectId = null;
        String milestone = null;
        String milestoneId = null;
        boolean oidc = false;
        Path oidcTokenFile = null;
        String url = null;
        String operationKey = null;
        if (ci) {
            projectId = CliOptions.required(context, PROJECT);
            milestone = CliOptions.valueOrNull(context, MILESTONE);
            milestoneId = CliOptions.valueOrNull(context, MILESTONE_ID);
            if (milestone != null && milestoneId != null) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            oidc = CliOptions.flag(context, OIDC);
            String oidcTokenFileText = CliOptions.valueOrNull(context, OIDC_TOKEN_FILE);
            if (oidcTokenFileText != null && !oidc) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            oidcTokenFile = oidcTokenFileText == null ? null : checkedOidcTokenFile(call, oidcTokenFileText);
            url = CliOptions.valueOrNull(context, URL);
            ciClient.validateUrl(url);
            operationKey = CiUploadClient.operationKey(CliOptions.required(context, OPERATION_KEY));
        }

        ScanOutcome scanned = scan(call, sources.find(call, operands, projectRoot, context), projectRoot, framework);

        if (unnumbered) {
            call.output().info(json.writeValueAsString(scanned.toUnnumbered()));
            return;
        }
        if (target == null && !ci) {
            call.output().info(json.writeValueAsString(scanned.toSummary(null, null)));
            return;
        }
        if (scanned.tests.isEmpty()) {
            throw new FailureException(ClientErrorCode.TESTS_FILE_INVALID, operands.getFirst(),
                    call.messages().get(TestsConvertCommand.problemKey(IngestProblem.NO_CASES)), "0");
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
                String response = ciClient.upload(call, new CiUploadClient.Request(uploadFile,
                        TestIngestFormat.MANIFEST_NDJSON.name(), Objects.requireNonNull(projectId), milestone,
                        milestoneId, null, null, true, oidc, oidcTokenFile, url, Objects.requireNonNull(operationKey)));
                call.output().info(response);
            } catch (IOException io) {
                // only the private temporary folder throws here: a manifest written to --out reports its own failure
                throw new FailureException(ErrorCode.TESTS_OUT_FAILED, io, ErrorPhrase.TEMPORARY_FILE.text(),
                        io.getClass().getSimpleName());
            } finally {
                deleteQuietly(tempFile);
                deleteQuietly(tempDir);
            }
            return;
        }

        writeManifest(Objects.requireNonNull(target), writtenSuite, scanned.tests);
        call.output().info(json.writeValueAsString(scanned.toSummary(writtenSuite, target)));
    }

    /** The name that {@code option} gives a suite or a variant, or null when it is not given. */
    static @Nullable String label(CommandContext context, String option) {
        String name = CliOptions.valueOrNull(context, option);
        if (name != null && TestNames.isInvalidLabel(name)) {
            throw new UsageException(ClientErrorCode.TESTS_SUITE_INVALID, "--" + option, name);
        }
        return name;
    }

    private ScanOutcome scan(CommandCall call, List<SourceFiles.SourceFile> found, Path projectRoot, @Nullable String framework) {
        List<Path> javaFiles = new ArrayList<>();
        Map<SourceScanLanguage, List<Path>> delegated = new EnumMap<>(SourceScanLanguage.class);
        for (SourceFiles.SourceFile file : found) {
            if (file.language() == SourceScanLanguage.JAVA) {
                javaFiles.add(file.path());
            } else {
                // JS/TS and Python are read by the parsers of their own languages (LanguageDiscovery).
                delegated.computeIfAbsent(file.language(), ignored -> new ArrayList<>()).add(file.path());
            }
        }
        return collect(call, parseJava(call, javaFiles, projectRoot), delegated, projectRoot, framework, found.size());
    }

    /**
     * Reads and parses the Java files side by side, on the common pool of the JVM, which bounds all scans of a resident
     * program together; the other requests have threads of their own. The files come in the order of {@code paths}, and of
     * several that cannot be read or parsed, the first of that order is told.
     */
    private List<JavaSourceFile> parseJava(CommandCall call, List<Path> paths, Path projectRoot) {
        return paths.parallelStream()
                .map(path -> attempt(() -> JavaSourceFile.parse(sources.text(call, path),
                        SourceFiles.relativize(path, projectRoot))))
                .toList().stream().map(Supplier::get).toList();
    }

    /** What {@code work} gave, or the refusal that it ended with, to be thrown where it is asked for. */
    private static <T> Supplier<T> attempt(Supplier<T> work) {
        try {
            T done = work.get();
            return () -> done;
        } catch (RuntimeException refused) {
            return () -> {
                throw refused;
            };
        }
    }

    /** Puts the tests of all languages together, so that a number on two tests is found whatever they are written in. */
    private ScanOutcome collect(CommandCall call, List<JavaSourceFile> javaFiles, Map<SourceScanLanguage, List<Path>> delegated,
            Path projectRoot, @Nullable String framework, int files) {
        TestCollection collection = new TestCollection();
        List<String> refusals = new ArrayList<>();
        Map<SourceScanLanguage, Integer> byLanguage = new EnumMap<>(SourceScanLanguage.class);
        JavaTestFinder java = new JavaTestFinder(javaFiles);
        java.addTo(collection, framework);
        int known = collection.tests().size();
        byLanguage.put(SourceScanLanguage.JAVA, known);
        for (Map.Entry<SourceScanLanguage, List<Path>> group : delegated.entrySet()) {
            LanguageDiscovery.Discovery found = discovery.discover(group.getKey(), group.getValue(), projectRoot, framework,
                    call.variables());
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
        refusals.addAll(0, collection.problems(true).stream().map(problem -> "- " + problem).toList());
        if (!refusals.isEmpty()) {
            throw new FailureException(ClientErrorCode.TESTS_DECLARATIONS_REFUSED, String.join("\n", refusals));
        }
        Map<String, String> displayNames = new HashMap<>();
        for (JavaTestFinder.JavaTest test : java.tests()) {
            String displayName = test.displayName();
            if (displayName != null) {
                displayNames.put(TestNames.clean(test.name()), TestNames.clean(displayName));
            }
        }
        return new ScanOutcome(files, collection.tests(), byLanguage, displayNames);
    }

    static Path checkedOidcTokenFile(CommandCall call, String raw) {
        Path p = call.path(raw, ErrorCode.INVALID_OPTION_VALUE);
        Path parent = p.getParent();
        if (parent != null) {
            NewTarget.refuseLinks(parent, raw, ErrorCode.INVALID_OPTION_VALUE, false);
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
        NewTarget.write(target, out -> {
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

    private static void rejectCiOptions(CommandContext context) {
        for (String name : CI_ONLY_OPTIONS) {
            if (CliOptions.given(context, name)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }
    }

    static void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            PinnedDirectory.discard(path);
        } catch (IOException failed) {
            // the scan itself is done; the private temporary file stays behind, and the log says why
            LOG.warn("The temporary scan file {} could not be deleted.", path, failed);
        }
    }

    private record ScanOutcome(int files, List<TestEntry> tests, Map<SourceScanLanguage, Integer> byLanguage,
            Map<String, String> displayNames) {

        /** The framework of the tests, which names their suite when no other name is given. */
        String onlyFramework() {
            List<String> frameworks = tests.stream().map(TestEntry::framework).filter(Objects::nonNull).distinct().sorted()
                    .toList();
            if (frameworks.size() != 1 || TestNames.isInvalidLabel(frameworks.getFirst())) {
                throw new UsageException(ClientErrorCode.TESTS_SUITE_REQUIRED, String.join(", ", frameworks));
            }
            return frameworks.getFirst();
        }

        private List<TestEntry> withoutNumber() {
            return tests.stream().filter(test -> test.caseIds().isEmpty()).toList();
        }

        Unnumbered toUnnumbered() {
            return new Unnumbered(files, 0, tests.size(), withoutNumber().stream()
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
            return new Summary(files, 0, tests.size(), cases, withoutNumber().size(), disabled,
                    langCounts, suite, firstTests, out == null ? null : out.toString());
        }
    }

    /**
     * What a scan prints: how many source files, tests, test case numbers on them, tests without a number and disabled tests
     * there are, the names of the first tests, and the suite and the file when one was written. No file is left out for its
     * size, so {@code skippedLargeFiles} is always 0; a field of the output stays until the next major version.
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
