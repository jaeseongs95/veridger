// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.ResultMessage;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.SuiteTests.SuiteTest;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestSyncResult.CaseWithoutTest;
import org.veridger.application.write.WriteResult.TestSyncResult.UnnumberedTest;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Replaces the links between the tests of one suite and the cases they check, and links those cases to 0..N active milestones.
 * The cases themselves are written in the ledger: a sync creates, changes and retires none, and takes none out of a milestone.
 * Everything is checked before the first write, so a refused sync changes nothing. Turning off the test of a case that a
 * milestone or the scope of open work still needs is refused for authors and CI callers.
 */
@Component
public class TestSyncOperation extends WriteOperation<TestSyncCommand, TestSyncResult> {

    /** The most tests of a manifest written inline; a larger suite is sent in bulk by the command line client. */
    public static final int MAX_TESTS = 200;
    private static final int MAX_SOURCE_REF = 200;
    /**
     * The most characters of the encoded target milestones that a staged manifest keeps: the width of
     * {@code test_ingest.target_milestones}.
     */
    static final int MAX_ENCODED_TARGETS = 4000;

    private final WriteGate gate;
    private final Rows rows;
    private final CommonCodeRepository codes;
    private final ProjectAttributeService attributes;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final LinkedTestRepository linkedTests;
    private final TestRunRepository runs;
    private final TestWaiverRepository waivers;
    private final TestMilestonePin milestonePin;
    private final TestStandings standings;
    private final TestScopes scopes;
    private final HistoryWriter history;
    private final Clock clock;
    private final TestIngestRepository ingests;
    private final ObjectProvider<TestIngestStore> store;
    private final TestIngestProperties limits;
    private final TestIngestRoom room;

    TestSyncOperation(WriteGate gate, ReceiptService receipts, Rows rows, CommonCodeRepository codes,
            ProjectAttributeService attributes, TestMilestones milestones, TestCaseRepository caseRepo,
            LinkedTestRepository linkedTests, TestRunRepository runs, TestWaiverRepository waivers,
            TestMilestonePin milestonePin, TestStandings standings, TestScopes scopes, HistoryWriter history,
            Clock clock, TestIngestRepository ingests, ObjectProvider<TestIngestStore> store,
            TestIngestProperties limits, TestIngestRoom room) {
        super(gate, receipts, ReceiptOperation.TEST_SYNC, TestSyncResult.class);
        this.gate = gate;
        this.rows = rows;
        this.codes = codes;
        this.attributes = attributes;
        this.milestones = milestones;
        this.caseRepo = caseRepo;
        this.linkedTests = linkedTests;
        this.runs = runs;
        this.waivers = waivers;
        this.milestonePin = milestonePin;
        this.standings = standings;
        this.scopes = scopes;
        this.history = history;
        this.clock = clock;
        this.ingests = ingests;
        this.store = store;
        this.limits = limits;
        this.room = room;
    }

    /** One target milestone with its links before the sync, held for the rest of the transaction. */
    private record MilestonePlan(TestMilestones.Milestone milestone, TestRunRepository.Summary summary,
            Map<String, TestCaseRepository.MilestoneLink> beforeLinks) {
    }

    /** The changes of milestone links that a sync made, over all target milestones. */
    private static final class LinkTally {
        private int linked;
        private int enabled;
        private int disabled;

        private boolean any() {
            return linked > 0 || enabled > 0 || disabled > 0;
        }
    }

    @Override
    protected Lookup resolve(TestSyncCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(), Scope.TEST_SYNC)));
    }

    @Override
    protected Prepared<TestSyncResult> prepare(TestSyncCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        int ways = (c.tests() != null ? 1 : 0) + (c.upload() != null ? 1 : 0) + (c.ingestId() != null ? 1 : 0);
        if (ways != 1) {
            throw ValidationException.invalid(SuiteTests.FIELD, ValidationReason.MUST_BE_EXACTLY_ONE_OF, "tests, upload",
                    "ingest_id");
        }
        if (c.suite() != null && c.tests() == null) {
            // the header of the file names the suite
            throw ValidationException.invalid("suite", ValidationReason.EXISTS_ONLY_FOR, SuiteTests.FIELD);
        }
        String sourceRef = limited("source_ref", c.sourceRef(), MAX_SOURCE_REF);
        int requestedMilestones = (c.milestoneId() != null && !c.milestoneId().isBlank() ? 1 : 0)
                + (c.milestone() != null && !c.milestone().isBlank() ? 1 : 0)
                + (c.milestoneIds() == null ? 0 : c.milestoneIds().size())
                + (c.milestones() == null ? 0 : c.milestones().size());
        if (requestedMilestones > TestCaseSaveCommand.MAX_MILESTONES) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(TestCaseSaveCommand.MAX_MILESTONES));
        }
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", project.value())
                .text("milestone_id", c.milestoneId())
                .text("milestone", c.milestone())
                .text("milestone_ids", encodeList(c.milestoneIds()))
                .text("milestones", encodeList(c.milestones()));
        if (c.upload() != null) {
            TestResultsOperation.Upload upload = upload(c.upload());
            return new Prepared<>(payload.text("upload_sha256", upload.sha256().hex())
                    .text("upload_size", Long.toString(upload.size())), ctx -> stage(ctx, project, c, upload));
        }
        if (c.ingestId() != null) {
            TestSyncCommand.FileTests file = c.file();
            if (file == null) {
                throw new IllegalStateException("the tests of a manifest file are read before sync");
            }
            String ingestId = c.ingestId().strip();
            SuiteTests suite = SuiteTests.of(file.suite(), file.tests(), IngestLimits.MAX_CASES);
            String digest = suite.digest();
            return new Prepared<>(payload.text("ingest_id", ingestId).text("manifest_sha256", digest)
                    .text("source_ref", sourceRef), ctx -> fromFile(ctx, project, c, ingestId, suite, sourceRef, digest));
        }
        SuiteTests suite = SuiteTests.of(c.suite(), c.tests(), MAX_TESTS);
        String digest = suite.digest();
        return new Prepared<>(payload.text("manifest_sha256", digest).text("source_ref", sourceRef),
                ctx -> execute(ctx, project, c, suite, sourceRef, digest));
    }

    private TestSyncResult execute(WriteContext ctx, ProjectId project, TestSyncCommand c, SuiteTests suite,
            @Nullable String sourceRef, String digest) {
        begin(ctx, project);
        List<TestMilestones.Milestone> targets = milestones.activeMilestones(project.value(), c.milestoneId(),
                c.milestone(), c.milestoneIds(), c.milestones());
        return sync(ctx, project, targets, suite, sourceRef, digest);
    }

    private void begin(WriteContext ctx, ProjectId project) {
        ctx.pinProject(rows, project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        milestones.requireEnabled(project.value());
    }

    private TestSyncResult stage(WriteContext ctx, ProjectId project, TestSyncCommand c,
            TestResultsOperation.Upload upload) {
        begin(ctx, project);
        if (store.getIfAvailable() == null) {
            throw ValidationException.invalid("upload", ValidationReason.TEST_INGEST_OFF);
        }
        List<TestMilestones.Milestone> targets = milestones.activeMilestones(project.value(), c.milestoneId(),
                c.milestone(), c.milestoneIds(), c.milestones());
        requireTargetsAllowed(ctx, targets);
        String stagedMilestone = targets.size() == 1 ? targets.getFirst().id() : null;
        List<String> msIds = targets.stream().map(TestMilestones.Milestone::id).toList();
        String encodedTargets = msIds.isEmpty() ? null : encodedTargets(c, msIds);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var staged = ingests.stagedManifest(project.value(), stagedMilestone, encodedTargets, false,
                ctx.author().value(), upload.sha256().hex(), upload.size()).filter(f -> f.purgeAfter().isAfter(now));
        if (staged.isPresent()) {
            return TestSyncResult.staged(project.value(), msIds, ctx.author().value(), ctx.login(),
                    room.answer(staged.orElseThrow()));
        }
        room.require(project.value(), ctx.author().value(), upload.size());
        TestIngestRepository.Ingest file = new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.value(),
                stagedMilestone, null, upload.sha256().hex(), upload.size(), TestIngestFormat.MANIFEST_NDJSON,
                IngestLimits.PARSER_VERSION, TestIngestState.STAGED, null, null, ctx.author().value(), now,
                now.plus(limits.abandonAfter()), encodedTargets, false);
        ingests.insert(file);
        return TestSyncResult.staged(project.value(), msIds, ctx.author().value(), ctx.login(), room.answer(file));
    }

    /**
     * The target milestones as a staged manifest keeps them. When they are too long to be kept, the refusal names the argument
     * that lists them and how many of these milestones one manifest can take, whichever of them are left out.
     */
    private static String encodedTargets(TestSyncCommand c, List<String> msIds) {
        String encoded = Objects.requireNonNull(encodeList(msIds));
        if (fitsStagedTargets(encoded)) {
            return encoded;
        }
        List<String> longestFirst = msIds.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        int most = msIds.size() - 1;
        while (most > 1 && !fitsStagedTargets(Objects.requireNonNull(encodeList(longestFirst.subList(0, most))))) {
            most--;
        }
        boolean byName = c.milestoneIds() == null || c.milestoneIds().isEmpty();
        throw ValidationException.invalid(byName ? "milestones" : "milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "1",
                Integer.toString(most));
    }

    private static boolean fitsStagedTargets(String encoded) {
        return encoded.codePointCount(0, encoded.length()) <= MAX_ENCODED_TARGETS;
    }

    private TestSyncResult fromFile(WriteContext ctx, ProjectId project, TestSyncCommand c, String ingestId,
            SuiteTests suite, @Nullable String sourceRef, String digest) {
        begin(ctx, project);
        TestIngestRepository.Ingest file = ingests.find(ingestId)
                .filter(i -> Objects.equals(i.projectId(), project.value())
                        && Objects.equals(i.createdBy(), ctx.author().value()) && i.runId() == null)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
        if (file.state() != TestIngestState.STAGED && file.state() != TestIngestState.PARSED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, file.state().name());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!file.purgeAfter().isAfter(now)) {
            throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(file.id()));
        }
        boolean callerSuppliedTargets = (c.milestoneId() != null && !c.milestoneId().isBlank())
                || (c.milestone() != null && !c.milestone().isBlank())
                || (c.milestoneIds() != null && !c.milestoneIds().isEmpty())
                || (c.milestones() != null && !c.milestones().isEmpty());
        List<TestMilestones.Milestone> targets;
        if (callerSuppliedTargets) {
            targets = milestones.activeMilestones(project.value(), c.milestoneId(), c.milestone(), c.milestoneIds(),
                    c.milestones());
        } else if (file.targetMilestones() != null && !file.targetMilestones().isBlank()) {
            List<String> storedIds = decodeTargetMilestones(file.targetMilestones());
            targets = milestones.activeMilestones(project.value(), null, null, storedIds, null);
        } else {
            targets = milestones.activeMilestones(project.value(), file.milestoneId(), null, null, null);
        }
        TestSyncResult synced = sync(ctx, project, targets, suite, sourceRef, digest);
        if (file.state() == TestIngestState.STAGED) {
            ingests.markParsed(file.id(), IngestLimits.PARSER_VERSION, now.plus(limits.retention()));
        }
        return synced.withUpload(new WriteResult.TestResultsResult.Upload(file.id(), file.byteSize(), file.fileSha256(),
                file.format().name(), file.byteSize(), TestIngestState.PARSED.name(), null));
    }

    /**
     * The file of a manifest as {@code upload} declares it: 1 byte to the largest file and a SHA-256. Its format, when
     * given, is {@code MANIFEST_NDJSON}.
     */
    static TestResultsOperation.Upload upload(TestResultsCommand.UploadInput input) {
        if (input.format() != null) {
            Tokens.parse("upload.format", input.format(), new TestIngestFormat[] {TestIngestFormat.MANIFEST_NDJSON});
        }
        TestResultsOperation.Upload declared = TestResultsOperation.upload(new TestResultsCommand.UploadInput(
                input.size(), input.sha256(), TestIngestFormat.TEST_NDJSON.name()));
        return new TestResultsOperation.Upload(declared.size(), declared.sha256(), TestIngestFormat.MANIFEST_NDJSON);
    }

    /** Refuses milestones that a CI caller may not write; shared by staging an upload and by applying a sync. */
    private static void requireTargetsAllowed(WriteContext ctx, List<TestMilestones.Milestone> targets) {
        if (ctx.ci() != null) {
            for (TestMilestones.Milestone m : targets) {
                ctx.ci().requireMilestone(m.id());
            }
        }
    }

    private TestSyncResult sync(WriteContext ctx, ProjectId project, List<TestMilestones.Milestone> targets,
            SuiteTests suite, @Nullable String sourceRef, String digest) {
        requireTargetsAllowed(ctx, targets);
        requireActiveKinds(suite);
        Map<String, LinkedTest> wanted = suite.links();
        Map<String, TestCaseRepository.Case> cases = requireActiveCases(project, wanted);
        requireOneTestEach(project, suite, wanted);
        List<UnnumberedTest> unnumbered = suite.unnumbered();
        if (!unnumbered.isEmpty() && attributes.of(project.value()).testCaseIdRequired()) {
            throw SuiteTests.refused(ValidationReason.TEST_CASE_ID_REQUIRED,
                    unnumbered.stream().map(UnnumberedTest::name).toList());
        }
        // the plans check every milestone before anything is written to one
        List<MilestonePlan> plans = targets.stream().map(m -> plan(ctx, project, m, wanted, cases)).toList();

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<LinkedTest> before = linkedTests.ofSuite(project.value(), suite.suite());
        boolean relinked = !Objects.equals(new HashSet<>(before), new HashSet<>(wanted.values()));
        if (relinked) {
            List<LinkedTestRepository.Conflict> conflicts = linkedTests.replaceSuite(project.value(), suite.suite(),
                    wanted.values(), ctx.author().value(), now);
            refuseConflicts(conflicts);
        }
        LinkTally tally = new LinkTally();
        plans.forEach(plan -> apply(ctx, project, plan, wanted, now, tally));

        List<CaseWithoutTest> lost = before.stream().filter(test -> !wanted.containsKey(test.caseId()))
                .map(test -> new CaseWithoutTest(test.caseId(), test.testName())).toList();
        Long historyId = null;
        if (relinked || tally.any()) {
            List<String> msNames = targets.stream().map(TestMilestones.Milestone::name).toList();
            ChangeSet changes = ChangeSet.empty()
                    .with("suite", null, suite.suite())
                    .with("tests", null, Integer.toString(suite.tests().size()))
                    .with("linked_cases", null, Integer.toString(wanted.size()))
                    .with("unnumbered_tests", null, Integer.toString(unnumbered.size()))
                    .with("unlinked_cases", null, Integer.toString(lost.size()))
                    .with("linked", null, Integer.toString(tally.linked))
                    .with("disabled", null, Integer.toString(tally.disabled))
                    .withIfChanged("milestones", null, msNames.isEmpty() ? null : String.join(", ", msNames))
                    .with("manifest_sha256", null, digest)
                    .withIfChanged("source_ref", null, sourceRef);
            historyId = appendSyncHistory(ctx, project, targets, changes);
        }
        return new TestSyncResult(WriteStatus.COMMITTED, project.value(), suite.suite(),
                targets.stream().map(TestMilestones.Milestone::id).toList(), suite.tests().size(), wanted.size(),
                unnumbered.size(), unnumbered.stream().limit(SuiteTests.SHOWN).toList(), lost.size(),
                lost.stream().limit(SuiteTests.SHOWN).toList(), tally.linked, tally.disabled, historyId,
                ctx.author().value(), ctx.login(), null);
    }

    /** Refuses a test whose class declares a kind that is not an active code of {@code TEST_CASE_KIND}. */
    private void requireActiveKinds(SuiteTests suite) {
        CodeCatalog kinds = codes.catalog(CodeGroup.TEST_CASE_KIND);
        Set<String> checked = new HashSet<>();
        List<SuiteTest> tests = suite.tests();
        for (int i = 0; i < tests.size(); i++) {
            if (checked.add(tests.get(i).kind())) {
                kinds.check(SuiteTests.FIELD + "[" + i + "].case_kind", CodeValue.of(tests.get(i).kind()), null);
            }
        }
    }

    /**
     * The cases that the numbers name, all of them active cases of the project. The number of another project is answered as one
     * that does not exist.
     */
    private Map<String, TestCaseRepository.Case> requireActiveCases(ProjectId project, Map<String, LinkedTest> wanted) {
        Map<String, TestCaseRepository.Case> cases = caseRepo.casesOfProject(project.value(), wanted.keySet());
        List<String> missing = new ArrayList<>();
        List<String> retired = new ArrayList<>();
        wanted.forEach((caseId, test) -> {
            TestCaseRepository.Case found = cases.get(caseId);
            if (found == null) {
                missing.add(caseId + " (" + test.testName() + ")");
            } else if (found.state() != TestCaseState.ACTIVE) {
                retired.add(caseId + " (" + test.testName() + ")");
            }
        });
        if (!missing.isEmpty()) {
            throw SuiteTests.refused(ValidationReason.TEST_CASES_NOT_FOUND, missing);
        }
        if (!retired.isEmpty()) {
            throw SuiteTests.refused(ValidationReason.TEST_CASES_RETIRED, retired);
        }
        return cases;
    }

    /** Refuses a number that another test of another suite carries; the same test in another suite has moved to this one. */
    private void requireOneTestEach(ProjectId project, SuiteTests suite, Map<String, LinkedTest> wanted) {
        refuseConflicts(linkedTests.conflicts(project.value(), suite.suite(), wanted.values()));
    }

    private static void refuseConflicts(List<LinkedTestRepository.Conflict> conflicts) {
        if (!conflicts.isEmpty()) {
            LinkedTestRepository.Conflict first = conflicts.getFirst();
            throw SuiteTests.onTwoTests(SuiteTests.FIELD, first.wanted().caseId(), first.wanted().testName(),
                    first.held().testName(), first.held().suite());
        }
    }

    /**
     * Holds a target milestone and checks what the sync does to it. A caller other than the console may not turn off the test of
     * a case that a gated milestone has not met, or that would leave the scope of open work with fewer unmet cases or empty.
     */
    private MilestonePlan plan(WriteContext ctx, ProjectId project, TestMilestones.Milestone m,
            Map<String, LinkedTest> wanted, Map<String, TestCaseRepository.Case> cases) {
        TestRunRepository.Summary summary = runs.ensureSummary(project.value(), m.id());
        milestonePin.pin(project.value(), m.id());
        Map<String, TestCaseRepository.MilestoneLink> links = caseRepo.milestoneLinks(project.value(), m.id());
        List<String> turnedOff = wanted.values().stream().filter(LinkedTest::disabled).map(LinkedTest::caseId)
                .filter(id -> links.containsKey(id) && !links.get(id).disabled()).toList();
        if (!ctx.session().console() && !turnedOff.isEmpty()) {
            requireNoneNeeded(project, m, turnedOff, wanted, cases);
        }
        return new MilestonePlan(m, summary, links);
    }

    private void requireNoneNeeded(ProjectId project, TestMilestones.Milestone m, List<String> turnedOff,
            Map<String, LinkedTest> wanted, Map<String, TestCaseRepository.Case> cases) {
        Map<String, TestStanding> current = standings.of(project.value(), m.id());
        if (attributes.of(project.value()).testGate()) {
            Set<String> owed = scopes.unmetSinceReturn(project.value(), m.id(), turnedOff);
            for (String caseId : turnedOff) {
                if (owed.contains(caseId) || !current.getOrDefault(caseId, TestStanding.NOT_RUN).satisfied()) {
                    throw ValidationException.invalid(SuiteTests.FIELD, ValidationReason.TEST_CASE_UNMET_PROTECTED, caseId,
                            m.name());
                }
            }
        }
        Map<String, TestCaseRepository.ScopeCandidate> enabledAfter = new LinkedHashMap<>();
        caseRepo.scopeCandidatesOfMilestone(project.value(), m.id()).forEach(c -> enabledAfter.put(c.id(), c));
        wanted.forEach((caseId, test) -> {
            if (test.disabled()) {
                enabledAfter.remove(caseId);
            } else {
                enabledAfter.put(caseId, TestScopes.candidate(Objects.requireNonNull(cases.get(caseId))));
            }
        });
        TestScopes.ScopeReduction reduction = scopes.checkMilestoneReduction(project.value(), m.id(),
                enabledAfter.values(), current);
        if (reduction.blocks()) {
            throw ValidationException.invalid(SuiteTests.FIELD, ValidationReason.TEST_SCOPE_REDUCED,
                    Integer.toString(reduction.unmetLost()), Integer.toString(reduction.beforeSize()),
                    Integer.toString(reduction.afterSize()));
        }
    }

    /** Links the cases of the tests to the milestone, enabled or disabled as their test is, and refreshes what it counts. */
    private void apply(WriteContext ctx, ProjectId project, MilestonePlan plan, Map<String, LinkedTest> wanted, Instant now,
            LinkTally total) {
        String milestoneId = plan.milestone().id();
        String author = ctx.author().value();
        List<TestCaseRepository.MilestoneLink> added = new ArrayList<>();
        LinkTally tally = new LinkTally();
        for (LinkedTest test : wanted.values()) {
            String caseId = test.caseId();
            TestCaseRepository.MilestoneLink prev = plan.beforeLinks().get(caseId);
            if (prev == null) {
                added.add(new TestCaseRepository.MilestoneLink(project.value(), caseId, milestoneId, test.disabled(),
                        plan.summary().publishSeq(), author, now));
                tally.linked++;
                tally.disabled += test.disabled() ? 1 : 0;
            } else if (prev.disabled() && !test.disabled()) {
                caseRepo.updateMilestoneLink(project.value(), caseId, milestoneId, false, plan.summary().publishSeq(),
                        author, now);
                tally.enabled++;
            } else if (!prev.disabled() && test.disabled()) {
                caseRepo.updateMilestoneLink(project.value(), caseId, milestoneId, true, prev.linkedSeq(), author, now);
                waivers.expireStandingOfCase(project.value(), milestoneId, caseId, author, now, "disabled in manifest");
                tally.disabled++;
            }
        }
        if (!added.isEmpty()) {
            caseRepo.linkCases(added);
        }
        if (tally.any()) {
            scopes.refreshMilestone(project.value(), milestoneId);
            standings.refreshSummary(project.value(), milestoneId);
        }
        total.linked += tally.linked;
        total.enabled += tally.enabled;
        total.disabled += tally.disabled;
    }

    /**
     * Appends the sync to the history of the plan of each target milestone (the milestone is the row's id and owner, so the
     * row stays a row of that milestone whatever links change later), or of the catalog of the project without one; the
     * first id. A sync changes many cases at once, so its row is of the plan and not of one case.
     */
    private long appendSyncHistory(WriteContext ctx, ProjectId project, List<TestMilestones.Milestone> targets,
            ChangeSet changes) {
        if (targets.isEmpty()) {
            return ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN, project.value(),
                    HistoryOp.EDIT, changes).withOwner(project.value()).withProject(project.value()));
        }
        long historyId = 0L;
        for (int i = 0; i < targets.size(); i++) {
            TestMilestones.Milestone target = targets.get(i);
            long hid = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN,
                    target.id(), HistoryOp.EDIT, changes).withOwner(target.id())
                    .withProject(project.value()).ofMilestone(target.id()));
            if (i == 0) {
                historyId = hid;
            }
        }
        return historyId;
    }

    /** Encodes a list unambiguously with length prefixes so ["a,b"] and ["a","b"] never collide in receipt digests. */
    static @Nullable String encodeList(@Nullable List<? extends @Nullable String> items) {
        if (items == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(items.size()).append(':');
        for (String item : items) {
            if (item == null) {
                sb.append("null;");
            } else {
                sb.append(item.length()).append(':').append(item).append(';');
            }
        }
        return sb.toString();
    }

    /** Decodes a list encoded by {@link #encodeList(List)} losslessly; throws on malformed input. */
    static List<@Nullable String> decodeList(String encoded) {
        int colon = encoded.indexOf(':');
        if (colon <= 0) {
            throw new IllegalStateException("Malformed encoded list: missing item count");
        }
        int count = parseNonNegativeInt(encoded, 0, colon, "item count");
        List<@Nullable String> out = new ArrayList<>(count);
        int pos = colon + 1;
        for (int i = 0; i < count; i++) {
            if (encoded.startsWith("null;", pos)) {
                out.add(null);
                pos += 5;
                continue;
            }
            int nextColon = encoded.indexOf(':', pos);
            if (nextColon <= pos) {
                throw new IllegalStateException("Malformed encoded list: missing item length");
            }
            int len = parseNonNegativeInt(encoded, pos, nextColon, "item length");
            int start = nextColon + 1;
            if (len > encoded.length() - start) {
                throw new IllegalStateException("Malformed encoded list: truncated item");
            }
            int end = start + len;
            if (end >= encoded.length() || encoded.charAt(end) != ';') {
                throw new IllegalStateException("Malformed encoded list: missing item terminator");
            }
            out.add(encoded.substring(start, end));
            pos = end + 1;
        }
        if (pos != encoded.length()) {
            throw new IllegalStateException("Malformed encoded list: trailing content");
        }
        return out;
    }

    private static List<String> decodeTargetMilestones(String encoded) {
        List<@Nullable String> ids = decodeList(encoded);
        List<String> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            if (id == null || id.isBlank()) {
                throw new IllegalStateException("Malformed encoded target_milestones: blank item");
            }
            out.add(id);
        }
        return List.copyOf(out);
    }

    private static int parseNonNegativeInt(String text, int start, int end, String label) {
        for (int i = start; i < end; i++) {
            char ch = text.charAt(i);
            if (ch < '0' || ch > '9') {
                throw new IllegalStateException("Malformed encoded list: invalid " + label);
            }
        }
        try {
            return Integer.parseInt(text, start, end, 10);
        } catch (NumberFormatException overflow) {
            throw new IllegalStateException("Malformed encoded list: " + label + " out of range", overflow);
        }
    }

    /**
     * An optional text, trimmed, refused when it is longer than {@code max} characters or holds what the database cannot store
     * as it is: a NUL or half of a surrogate pair.
     */
    static @Nullable String limited(String path, @Nullable String raw, int max) {
        String value = raw == null || raw.isBlank() ? null : raw.strip();
        if (value == null) {
            return null;
        }
        value.codePoints().filter(ResultMessage::unstorable).findFirst().ifPresent(cp -> {
            throw ValidationException.invalid(path, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(cp));
        });
        if (value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(path, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
        return value;
    }
}
