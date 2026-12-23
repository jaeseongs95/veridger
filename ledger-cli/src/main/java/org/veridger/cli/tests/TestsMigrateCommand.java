// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.write.TestCaseMigration.MigrationCase;
import org.veridger.application.write.TestCaseMigration.RenumberRequest;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliPaths;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.MigrationStep;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.cli.tests.MigrationFiles.Cases;
import org.veridger.cli.tests.MigrationFiles.FileChange;
import org.veridger.cli.tests.MigrationFiles.Plan;
import org.veridger.cli.tests.MigrationFiles.Renumber;
import org.veridger.cli.tests.MigrationFiles.Report;
import org.veridger.cli.tests.MigrationFiles.StepFile;
import org.veridger.cli.tests.MigrationFiles.StoredCase;
import org.veridger.cli.tests.MigrationSource.Edit;
import org.veridger.cli.tests.SourceEdits.ByteEdit;
import org.veridger.domain.value.Sha256;
import org.veridger.files.FileKind;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PosixAccess;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code tests-migrate export --project=<id> --out=<file>}, {@code tests-migrate plan <path>... --out=<file> [--cases=<file>]
 * [--kind='<glob>=<KIND>'...] [--js-sdk=<file>] [--root=<dir>] [--lang=java,js,python] [--exclude=<glob>...]},
 * {@code tests-migrate renumber <file> --out=<file>} and
 * {@code tests-migrate apply <file> [--root=<dir>]}: moves the tests of a project of Veridger 17 to the kinds and the numbers that
 * the sources state themselves.
 *
 * <p>{@code export} and {@code renumber} work on the ledger database and write the same file, the test cases of the project with
 * their earlier test names, which {@code plan} takes. {@code renumber} asks for the new numbers while its result file is open, so a
 * file that cannot be made stops it before a number changes. The same request may be sent again: a case gets one new number.
 *
 * <p>{@code plan} reads the sources and writes what it would change, and the full lists of what is not certain, to a file; it
 * changes no source. {@code apply} makes the edits of that file in the bytes of the sources. A file that is neither as it was
 * when the plan was made nor as the plan leaves it stops the command before anything is written, so running it again after an
 * interruption goes on where it stopped, and running it once more changes nothing.
 */
@Component
public class TestsMigrateCommand implements Command {

    static final String PROJECT = "project";
    static final String OUT = "out";
    static final String CASES = "cases";
    static final String KIND = "kind";
    static final String JS_SDK = "js-sdk";

    private static final int MAX_KINDS_FILE_BYTES = 65_536;
    /** The files between the steps are as large as a file of test results may be. */
    private static final int MAX_STEP_FILE_BYTES = Math.toIntExact(IngestLimits.MAX_FILE_BYTES);
    private static final String BYTE_ORDER_MARK = "\uFEFF";

    private final ObjectProvider<CliLedger> ledger;
    private final JsonMapper json;
    private final CliOutput output;
    private final LanguageDiscovery languages;
    private final SourceFiles sources;

    @org.springframework.beans.factory.annotation.Autowired
    TestsMigrateCommand(ObjectProvider<CliLedger> ledger, JsonMapper json, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.json = json;
        this.output = output;
        this.languages = new LanguageDiscovery(TestsScanCommand.DISCOVERY_TIME);
        this.sources = new SourceFiles(messages, TestFileSet.MAX_FILES, Files::list);
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_MIGRATE;
    }

    @Override
    public Set<String> options() {
        return Set.of(PROJECT, SourceFiles.ROOT_OPTION, OUT, CASES, KIND, JS_SDK, SourceFiles.LANG, SourceFiles.EXCLUDE);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        MigrationStep step = MigrationStep.parse(operands.getFirst())
                .orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE));
        Set<String> allowed = optionsOf(step);
        if (options().stream().anyMatch(option -> !allowed.contains(option) && arguments.containsOption(option))) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        List<String> rest = operands.subList(1, operands.size());
        switch (step) {
            case EXPORT -> export(rest, arguments);
            case PLAN -> plan(rest, arguments);
            case RENUMBER -> renumber(CliOptions.onlyOperand(rest), arguments);
            case APPLY -> apply(CliOptions.onlyOperand(rest), SourceFiles.root(arguments));
        }
    }

    private static Set<String> optionsOf(MigrationStep step) {
        return switch (step) {
            case EXPORT -> Set.of(PROJECT, OUT);
            case PLAN -> Set.of(SourceFiles.ROOT_OPTION, OUT, CASES, KIND, JS_SDK, SourceFiles.LANG, SourceFiles.EXCLUDE);
            case RENUMBER -> Set.of(OUT);
            case APPLY -> Set.of(SourceFiles.ROOT_OPTION);
        };
    }

    // --- export and renumber, on the ledger database

    private void export(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String projectId = CliOptions.required(arguments, PROJECT);
        Path target = TestsScanCommand.checkedOutTarget(CliOptions.required(arguments, OUT));
        CliLedger database = DatabaseBeans.require(ledger);
        writeCases(target, projectId, () -> database.call(() -> database.testCaseMigration().migrationCases(projectId)));
    }

    private void renumber(String raw, ApplicationArguments arguments) {
        Path target = TestsScanCommand.checkedOutTarget(CliOptions.required(arguments, OUT));
        Renumber request = readStep(raw, Renumber.class);
        List<RenumberRequest> requests = request.cases().stream()
                .map(wanted -> new RenumberRequest(wanted.caseId(), wanted.kind())).toList();
        CliLedger database = DatabaseBeans.require(ledger);
        writeCases(target, request.projectId(), () -> database.call(() ->
                database.testCaseMigration().renumber(request.projectId(), requests, database.actor())));
    }

    /** Asks the ledger for the cases once the new file is open, so nothing is asked of it when the file cannot be made. */
    private void writeCases(Path target, String projectId, Supplier<List<MigrationCase>> asked) {
        List<StoredCase> cases = new ArrayList<>();
        TestsScanCommand.writeNew(target, out -> {
            asked.get().forEach(found -> cases.add(new StoredCase(found.caseId(), found.testRef())));
            out.write(bytesOf(new Cases(projectId, cases)));
        });
        output.info(json.writeValueAsString(new Exported(projectId, cases.size(), target.toString())));
    }

    // --- plan

    private void plan(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        Path root = SourceFiles.root(arguments);
        String out = CliOptions.required(arguments, OUT);
        Path target = TestsScanCommand.checkedOutTarget(out);
        Path renumberTarget = TestsScanCommand.checkedOutTarget(renumberName(out));
        String casesFile = CliOptions.valueOrNull(arguments, CASES);
        Cases cases = casesFile == null ? null : readStep(casesFile, Cases.class);
        TestKindRules rules = rules(root, arguments.getOptionValues(KIND));
        List<String> jsOptions = jsOptions(CliOptions.valueOrNull(arguments, JS_SDK));

        SourceFiles.Found found = sources.find(operands, root, arguments);
        Map<String, String> texts = new HashMap<>();
        List<JavaMigrationReader.Source> javaFiles = new ArrayList<>();
        Map<SourceScanLanguage, List<Path>> scripts = new EnumMap<>(SourceScanLanguage.class);
        for (SourceFiles.SourceFile file : found.files()) {
            if (!file.path().startsWith(root)) {
                throw new UsageException(ErrorCode.TESTS_MIGRATE_OUTSIDE_ROOT, file.path().toString(), root.toString());
            }
            String path = SourceFiles.relativize(file.path(), root);
            String text = sources.text(file.path());
            texts.put(path, text);
            if (file.language() == SourceScanLanguage.JAVA) {
                javaFiles.add(new JavaMigrationReader.Source(JavaSourceFile.parse(text, path), text));
            } else {
                scripts.computeIfAbsent(file.language(), _ -> new ArrayList<>()).add(file.path());
            }
        }
        List<MigrationSource> read = new ArrayList<>(JavaMigrationReader.read(javaFiles));
        Set<String> readByJava = Set.copyOf(read.stream().map(MigrationSource::path).toList());
        scripts.forEach((language, files) -> read.addAll(List.of(json.readValue(languages.readForMigration(language, files, root,
                language == SourceScanLanguage.JS ? jsOptions : List.of()), MigrationSource[].class))));

        MigrationPlanner.Decision decision = MigrationPlanner.decide(read, rules, cases);
        List<FileChange> changes = new ArrayList<>();
        decision.edits().forEach((path, edits) ->
                changes.add(change(path, Objects.requireNonNull(texts.get(path)), edits, readByJava.contains(path))));
        boolean renumbers = cases != null && !decision.renumber().isEmpty();
        if (renumbers) {
            write(renumberTarget, new Renumber(cases.projectId(), decision.renumber()));
        }
        write(target, new Plan(decision.report(), changes));
        output.info(json.writeValueAsString(Summary.of(found, changes.size(), decision.report(), target,
                renumbers ? renumberTarget : null)));
    }

    /** The name of the list of numbers to issue again, beside the plan. */
    private static String renumberName(String out) {
        String suffix = ".json";
        return (out.endsWith(suffix) ? out.substring(0, out.length() - suffix.length()) : out) + "-renumber" + suffix;
    }

    /** The rules of the file of the project, and behind them the ones of the command line. */
    private static TestKindRules rules(Path root, @Nullable List<String> given) {
        TestKindRules rules = new TestKindRules();
        Path file = root.resolve(TestKindRules.FILE_NAME);
        try {
            if (PathGuards.readPlainIfPresent(file).isPresent()) {
                rules.addLines(CliPaths.readText(file, MAX_KINDS_FILE_BYTES));
            }
        } catch (IOException | IllegalArgumentException refused) {
            throw new UsageException(ErrorCode.TESTS_MIGRATE_KIND_INVALID, refused, file.toString(), reasonOf(refused));
        }
        for (String rule : given == null ? List.<String>of() : given) {
            try {
                rules.add(rule.strip());
            } catch (IllegalArgumentException refused) {
                throw new UsageException(ErrorCode.TESTS_MIGRATE_KIND_INVALID, refused, "--" + KIND, reasonOf(refused));
            }
        }
        return rules;
    }

    private static List<String> jsOptions(@Nullable String sdk) {
        if (sdk == null) {
            return List.of();
        }
        Path file = CliPaths.input(sdk, ErrorCode.INVALID_OPTION_VALUE);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return List.of("--sdk=" + file);
    }

    /** @param countsMark whether the places of the edits count a byte order mark, which the scripts of the languages leave out */
    private static FileChange change(String path, String text, List<Edit> edits, boolean countsMark) {
        List<ByteEdit> inBytes;
        if (countsMark || !text.startsWith(BYTE_ORDER_MARK)) {
            inBytes = SourceEdits.inBytes(text, edits);
        } else {
            int mark = BYTE_ORDER_MARK.getBytes(StandardCharsets.UTF_8).length;
            inBytes = SourceEdits.inBytes(text.substring(1), edits).stream()
                    .map(edit -> new ByteEdit(edit.start() + mark, edit.end() + mark, edit.text())).toList();
        }
        byte[] before = text.getBytes(StandardCharsets.UTF_8);
        return new FileChange(path, Sha256.ofBytes(before).hex(), Sha256.ofBytes(SourceEdits.apply(before, inBytes)).hex(), inBytes);
    }

    private void write(Path target, StepFile content) {
        TestsScanCommand.writeNew(target, out -> out.write(bytesOf(content)));
    }

    private byte[] bytesOf(StepFile content) {
        ObjectNode file = json.createObjectNode().put("format", content.format()).put("format_version", MigrationFiles.VERSION);
        json.valueToTree(content).properties().forEach(field -> file.set(field.getKey(), field.getValue()));
        return json.writerWithDefaultPrettyPrinter().writeValueAsBytes(file);
    }

    private <T> T readStep(String raw, Class<T> type) {
        Path file = CliPaths.input(raw, ErrorCode.INVALID_OPTION_VALUE);
        try {
            JsonNode root = json.readTree(CliPaths.readText(file, MAX_STEP_FILE_BYTES));
            if (!root.isObject()) {
                throw new UsageException(ErrorCode.TESTS_MIGRATE_FILE_INVALID, file.toString(), "it is not a JSON object");
            }
            return json.treeToValue(root, type);
        } catch (IOException | JacksonException refused) {
            throw new UsageException(ErrorCode.TESTS_MIGRATE_FILE_INVALID, refused, file.toString(), reasonOf(refused));
        }
    }

    /** What the innermost cause says, in one line. */
    private static String reasonOf(Throwable refused) {
        Throwable cause = refused;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? cause.getClass().getSimpleName() : message.lines().findFirst().orElse("");
    }

    // --- apply

    private void apply(String raw, Path root) {
        Plan plan = readStep(raw, Plan.class);
        List<FileChange> open = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        for (FileChange change : plan.files()) {
            try {
                String now = Sha256.ofBytes(PathGuards.readPlainFile(resolve(root, change.path()), SourceFiles.MAX_FILE_BYTES)).hex();
                if (Objects.equals(now, change.before())) {
                    open.add(change);
                } else if (!Objects.equals(now, change.after())) {
                    refused.add("- " + change.path());
                }
            } catch (IOException unreadable) {
                refused.add("- " + change.path() + " (" + unreadable.getClass().getSimpleName() + ")");
            }
        }
        if (!refused.isEmpty()) {
            throw new FailureException(ErrorCode.TESTS_MIGRATE_CHANGED, String.join("\n", refused));
        }
        for (FileChange change : open) {
            write(root, change);
        }
        boolean kindsFileIsDone = plan.report().undecidedKinds().isEmpty()
                && Files.isRegularFile(root.resolve(TestKindRules.FILE_NAME), LinkOption.NOFOLLOW_LINKS);
        output.info(json.writeValueAsString(new Applied(open.size(), plan.files().size() - open.size(),
                plan.report().undecidedKinds().size(), plan.report().oldMarkersLeft(),
                kindsFileIsDone ? TestKindRules.FILE_NAME : null)));
    }

    /** The file that a plan names below {@code root}; a path that leads elsewhere is no path of a plan. */
    private static Path resolve(Path root, String path) {
        try {
            Path file = PathGuards.userPath(root.resolve(PathGuards.requireSafeText(path)).toString());
            if (file.startsWith(root) && !Objects.equals(file, root)) {
                return file;
            }
        } catch (InvalidPathException refused) {
            throw new UsageException(ErrorCode.TESTS_MIGRATE_OUTSIDE_ROOT, refused, path, root.toString());
        }
        throw new UsageException(ErrorCode.TESTS_MIGRATE_OUTSIDE_ROOT, path, root.toString());
    }

    /** Makes the edits of one file, which is checked once more in the folder that it is replaced in. */
    private static void write(Path root, FileChange change) {
        Path file = resolve(root, change.path());
        String name = file.getFileName().toString();
        try (PinnedDirectory folder = PinnedDirectory.open(file.getParent())) {
            byte[] before = folder.readAllBytes(name, SourceFiles.MAX_FILE_BYTES);
            if (!Objects.equals(Sha256.ofBytes(before).hex(), change.before())) {
                throw new FailureException(ErrorCode.TESTS_MIGRATE_CHANGED, "- " + change.path());
            }
            byte[] after = SourceEdits.apply(before, change.edits());
            if (!Objects.equals(Sha256.ofBytes(after).hex(), change.after())) {
                throw new FailureException(ErrorCode.TESTS_MIGRATE_CHANGED, "- " + change.path());
            }
            NewFile likeBefore = FileKind.of(file) == FileKind.POSIX
                    ? new NewFile(PosixAccess.read(file).modeText(), true, null, null, null, NewFile.Existing.PLAIN_FILE)
                    : NewFile.of(NewFileMode.PRIVATE);
            folder.writeAtomic(name, likeBefore, out -> out.write(after));
        } catch (IOException | IllegalArgumentException failed) {
            throw new FailureException(ErrorCode.TESTS_MIGRATE_WRITE_FAILED, failed, change.path(),
                    failed.getClass().getSimpleName());
        }
    }

    /** What {@code export} and {@code renumber} print: the project, how many test cases the file holds, and the file. */
    private record Exported(String projectId, int cases, String out) {
    }

    /** What {@code plan} prints: how much of the report there is, and the files with all of it. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record Summary(int files, int skippedLargeFiles, int filesToChange, int tests, int numbered, @Nullable Integer paired,
            int oldMarkersLeft, int undecidedKinds, int unreadableTests, @Nullable Integer testsWithoutCase,
            @Nullable Integer testsWithSeveralCases, @Nullable Integer casesWithoutTest, @Nullable Integer casesWithSeveralTests,
            @Nullable Integer otherKinds, int outerMarkersLeft, String out, @Nullable String renumber) {

        static Summary of(SourceFiles.Found found, int filesToChange, Report report, Path out, @Nullable Path renumber) {
            return new Summary(found.files().size() + found.tooLarge(), found.tooLarge(), filesToChange, report.tests(),
                    report.numbered(), report.paired(), report.oldMarkersLeft(), report.undecidedKinds().size(),
                    report.unreadableTests().size(), sizeOf(report.testsWithoutCase()), sizeOf(report.testsWithSeveralCases()),
                    sizeOf(report.casesWithoutTest()), sizeOf(report.casesWithSeveralTests()), sizeOf(report.otherKinds()),
                    report.outerMarkersLeft().size(), out.toString(), renumber == null ? null : renumber.toString());
        }

        private static @Nullable Integer sizeOf(@Nullable Collection<?> list) {
            return list == null ? null : list.size();
        }
    }

    /**
     * What {@code apply} prints.
     *
     * @param changed        how many files it changed
     * @param unchanged      how many it had changed before
     * @param undecidedKinds how many classes, modules and files still need their kind
     * @param oldMarkersLeft how many tests keep their old marker
     * @param obsoleteFile   the file of kinds that nothing reads any more, or null while the project still needs it
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record Applied(int changed, int unchanged, int undecidedKinds, int oldMarkersLeft, @Nullable String obsoleteFile) {
    }
}
