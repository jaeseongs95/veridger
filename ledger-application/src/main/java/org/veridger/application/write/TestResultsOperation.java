// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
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
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.tests.ingest.TestNames;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestRunRepository.CaseResult;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Records a run of test cases for a milestone (inline results, staged file upload, or publishing a sealed ingest).
 * Every reported case must be active and linked to the milestone in {@code test_case_milestone}. Publishing allocates
 * the next monotonic {@code publish_seq} on {@code test_ms_summary}, advances {@code test_case_state}, refreshes the
 * eager milestone summary, and records one {@code test_run} history entry.
 */
@Component
public class TestResultsOperation extends WriteOperation<TestResultsCommand, TestResultsResult> {

    /** The most results of a run written inline; a larger run is sent in bulk by the command line client. */
    public static final int MAX_RESULTS = 200;
    /** The most characters of a run key and of an environment. */
    public static final int MAX_RUN_KEY = 128;
    public static final int MAX_ENVIRONMENT = 500;

    private final WriteGate gate;
    private final Rows rows;
    private final IdAllocator ids;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestMilestonePin milestonePin;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;
    private final TestIngestRepository ingests;
    private final TestIngestRoom room;
    private final ObjectProvider<TestIngestStore> store;
    private final TestIngestProperties limits;
    private final WorkRuleAckGate workRuleAckGate;
    private final TestResultRows resultRows;

    TestResultsOperation(WriteGate gate, ReceiptService receipts, Rows rows, IdAllocator ids,
            TestMilestones milestones, TestCaseRepository caseRepo, TestRunRepository runs,
            TestMilestonePin milestonePin, TestStandings standings, HistoryWriter history, Clock clock,
            TestIngestRepository ingests, ObjectProvider<TestIngestStore> store, TestIngestProperties limits,
            TestIngestRoom room, WorkRuleAckGate workRuleAckGate, TestResultRows resultRows) {
        super(gate, receipts, ReceiptOperation.TEST_RESULTS, TestResultsResult.class);
        this.gate = gate;
        this.rows = rows;
        this.ids = ids;
        this.milestones = milestones;
        this.caseRepo = caseRepo;
        this.runs = runs;
        this.milestonePin = milestonePin;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
        this.ingests = ingests;
        this.room = room;
        this.store = store;
        this.limits = limits;
        this.workRuleAckGate = workRuleAckGate;
        this.resultRows = resultRows;
    }

    @Override
    protected boolean enforceRulesAck() {
        return false;
    }

    private void authorizeUpload(WriteContext ctx, ProjectId project) {
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_UPLOAD)));
        if (!AuthorId.isCiSessionId(ctx.author().value())) {
            workRuleAckGate.requireAcknowledged(ctx.author(), ctx.session().channel(), ctx.session().console(),
                    List.of(project), ctx.workRuleHeads());
        }
    }

    /** The file of a run as {@code upload} declares it. */
    record Upload(long size, Sha256 sha256, TestIngestFormat format) {
    }

    @Override
    protected Resolution resolve(TestResultsCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.TEST_UPLOAD));
    }

    @Override
    protected Prepared<TestResultsResult> prepare(TestResultsCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        int ways = (c.results() != null ? 1 : 0) + (c.upload() != null ? 1 : 0) + (c.ingestId() != null ? 1 : 0);
        if (ways != 1) {
            throw ValidationException.invalid("results", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "results, upload",
                    "ingest_id");
        }
        String runKey = VisibleText.text("run_key", c.runKey(), false, true, MAX_RUN_KEY);
        String environment = TestSyncOperation.limited("environment", c.environment(), MAX_ENVIRONMENT);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("milestone_id", VisibleText.text("milestone_id", c.milestoneId(), false, true))
                .text("milestone", VisibleText.text("milestone", c.milestone(), false, true)).text("run_key", runKey)
                .text("environment", environment);
        if (c.upload() != null) {
            Upload upload = upload(c.upload());
            String params = uploadDigest(upload, environment);
            return new Prepared<>(payload.text("upload_sha256", upload.sha256().hex())
                    .text("upload_size", Long.toString(upload.size())).text("upload_format", upload.format().name()),
                    ctx -> begin(ctx, project, c, upload, runKey, environment, params));
        }
        if (c.ingestId() != null) {
            String ingestId = ingestId(c.ingestId());
            return new Prepared<>(payload.text("ingest_id", ingestId), ctx -> publishIngest(ctx, project, ingestId));
        }
        List<CaseResult> entries = entries(c.results());
        String params = TestResultRows.runDigest(entries, environment);
        return new Prepared<>(payload.text("results_sha256", params),
                ctx -> execute(ctx, project, c, entries, runKey, environment, params));
    }

    private TestResultsResult execute(WriteContext ctx, ProjectId project, TestResultsCommand c, List<CaseResult> entries,
            @Nullable String givenKey, @Nullable String environment, String params) {
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        authorizeUpload(ctx, project);
        milestones.requireEnabled(project.value());
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
        if (ctx.ci() != null) {
            ctx.ci().requireMilestone(milestone.id());
        }
        String runKey = givenKey != null ? givenKey : UUID.randomUUID().toString();
        if (givenKey != null) {
            var known = runs.runByKey(project.value(), givenKey);
            if (known.isPresent()) {
                TestRunRepository.Run run = known.orElseThrow();
                if (!Objects.equals(run.paramsSha256(), params) || !Objects.equals(run.milestoneId(), milestone.id())) {
                    throw ValidationException.invalid("run_key", ValidationReason.TEST_RUN_KEY_REUSED, run.id());
                }
                TestTally tally = TestTally.of(standings.of(project.value(), milestone.id()).values());
                return result(ctx, project, milestone, run, true, tally, null);
            }
        }
        TestRunRepository.Summary summary = runs.ensureSummary(project.value(), milestone.id());
        milestonePin.pin(project.value(), milestone.id());
        if (caseRepo.milestoneLinks(project.value(), milestone.id()).isEmpty()) {
            throw ValidationException.invalid("milestone_id", ValidationReason.TEST_MILESTONE_EMPTY);
        }
        List<CaseResult> results = resolve(project.value(), milestone.id(), entries);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long runNo = ids.nextTestRunNo(row.code());
        String runId = TestRunId.of(row.code(), runNo).value();
        int pass = count(results, TestOutcome.PASS);
        int fail = count(results, TestOutcome.FAIL);
        int error = count(results, TestOutcome.ERROR);
        int skip = count(results, TestOutcome.SKIP);
        int flaky = (int) results.stream().filter(r -> r.result().flaky()).count();
        String ciSubject = ctx.ci() == null ? null : ctx.ci().ciSubject();
        String ciRef = ctx.ci() == null ? null : ctx.ci().ciRef();
        String ciCommit = ctx.ci() == null ? null : ctx.ci().ciCommit();
        runs.insertRun(new TestRunRepository.Run(runId, project.value(), milestone.id(), runNo,
                runKey, params, environment, source(ctx.author()), ciSubject, ciRef, ciCommit, 1,
                TestRunState.OPEN, null, 0, 0, 0, 0, 0, ctx.author().value(), now, null, 0));
        runs.addShard(runId, new TestRunRepository.Shard(1, params, results.size()), results, ctx.author().value(), now);
        // the shard moved the version of the run on
        TestRunRepository.Run open = runs.run(runId).orElseThrow();
        long seq = runs.nextPublishSeq(summary);
        runs.publish(open, seq, pass, fail, error, skip, flaky, now);
        runs.applyRun(project.value(), milestone.id(), open, seq, now);
        TestTally tally = standings.refreshSummary(project.value(), milestone.id());
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("run_key", null, runKey)
                .with("environment", null, environment)
                .with("results", null, Integer.toString(results.size()))
                .with("pass", null, Integer.toString(pass))
                .with("fail", null, Integer.toString(fail))
                .with("error", null, Integer.toString(error))
                .with("skip", null, Integer.toString(skip))
                .with("flaky", null, Integer.toString(flaky));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_RUN, runId, HistoryOp.CREATE,
                changes).withOwner(runId).withProject(project.value()).ofMilestone(milestone.id()));
        TestRunRepository.Run published = new TestRunRepository.Run(runId, project.value(), milestone.id(), runNo,
                runKey, params, environment, open.source(), ciSubject, ciRef, ciCommit, 1, TestRunState.PUBLISHED,
                seq, pass, fail, error, skip, flaky, ctx.author().value(), now, now, open.version() + 1);
        return result(ctx, project, milestone, published, false, tally, historyId);
    }

    private static TestResultsResult result(WriteContext ctx, ProjectId project, TestMilestones.Milestone milestone,
            TestRunRepository.Run run, boolean replayed, TestTally tally, @Nullable Long historyId) {
        return result(ctx, project, milestone, run, replayed, tally, historyId, null);
    }

    private static TestResultsResult result(WriteContext ctx, ProjectId project, TestMilestones.Milestone milestone,
            TestRunRepository.Run run, boolean replayed, TestTally tally, @Nullable Long historyId,
            TestResultsResult.@Nullable Upload upload) {
        return new TestResultsResult(WriteStatus.COMMITTED, project.value(), milestone.id(), run.id(), run.runKey(),
                replayed, run.pass(), run.fail(), run.error(), run.skip(), run.flaky(), tally.members(),
                tally.met() + tally.waived(), tally.unmet(), historyId, ctx.author().value(), ctx.login(),
                run.state().name(), upload);
    }

    private TestResultsResult begin(WriteContext ctx, ProjectId project, TestResultsCommand c, Upload upload,
            @Nullable String givenKey, @Nullable String environment, String params) {
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        authorizeUpload(ctx, project);
        milestones.requireEnabled(project.value());
        if (store.getIfAvailable() == null) {
            throw ValidationException.invalid("upload", ValidationReason.TEST_INGEST_OFF);
        }
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
        if (ctx.ci() != null) {
            ctx.ci().requireMilestone(milestone.id());
        }
        runs.ensureSummary(project.value(), milestone.id());
        milestonePin.pin(project.value(), milestone.id());
        if (caseRepo.milestoneLinks(project.value(), milestone.id()).isEmpty()) {
            throw ValidationException.invalid("milestone_id", ValidationReason.TEST_MILESTONE_EMPTY);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String runKey = givenKey != null ? givenKey : UUID.randomUUID().toString();
        TestRunRepository.Run reopened = null;
        if (givenKey != null) {
            var known = runs.runByKey(project.value(), givenKey);
            if (known.isPresent()) {
                TestRunRepository.Run run = known.orElseThrow();
                if (!Objects.equals(run.milestoneId(), milestone.id())) {
                    throw ValidationException.invalid("run_key", ValidationReason.TEST_RUN_KEY_REUSED, run.id());
                }
                var file = ingests.ofRun(project.value(), run.id());
                boolean sameFile = file.isPresent() && Objects.equals(run.paramsSha256(), params)
                        && Objects.equals(file.orElseThrow().createdBy(), ctx.author().value());
                switch (run.state()) {
                    case PUBLISHED, OPEN, SEALED -> {
                        if (!sameFile || file.orElseThrow().state() == TestIngestState.FAILED
                                || file.orElseThrow().state() == TestIngestState.PURGED
                                        && run.state() != TestRunState.PUBLISHED) {
                            throw ValidationException.invalid("run_key", ValidationReason.TEST_RUN_KEY_REUSED, run.id());
                        }
                        TestTally tally = TestTally.of(standings.of(project.value(), milestone.id()).values());
                        return result(ctx, project, milestone, run, true, tally, null, room.answer(file.orElseThrow()));
                    }
                    case FAILED_IMPORT, ABANDONED -> {
                        if (runs.shards(run.id()) > 0) {
                            throw ValidationException.invalid("run_key", ValidationReason.TEST_RUN_KEY_REUSED, run.id());
                        }
                        reopened = run;
                    }
                }
            }
        }
        room.require(project.value(), ctx.author().value(), upload.size());
        TestRunRepository.Run open;
        if (reopened != null) {
            if (!runs.reopen(reopened, params, environment)) {
                throw new IllegalStateException("the run changed under its project lock: " + reopened.id());
            }
            open = runs.run(reopened.id()).orElseThrow();
        } else {
            long runNo = ids.nextTestRunNo(row.code());
            String runId = TestRunId.of(row.code(), runNo).value();
            open = new TestRunRepository.Run(runId, project.value(), milestone.id(), runNo, runKey, params,
                    environment, source(ctx.author()),
                    ctx.ci() == null ? null : ctx.ci().ciSubject(),
                    ctx.ci() == null ? null : ctx.ci().ciRef(),
                    ctx.ci() == null ? null : ctx.ci().ciCommit(),
                    1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    ctx.author().value(), now, null, 0);
            runs.insertRun(open);
        }
        TestIngestRepository.Ingest file = new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.value(),
                milestone.id(), open.id(), upload.sha256().hex(), upload.size(), upload.format(),
                IngestLimits.PARSER_VERSION, TestIngestState.STAGED, null, null, ctx.author().value(), now,
                now.plus(limits.abandonAfter()));
        ingests.insert(file);
        TestTally tally = TestTally.of(standings.of(project.value(), milestone.id()).values());
        return result(ctx, project, milestone, open, false, tally, null, room.answer(file));
    }

    private TestResultsResult publishIngest(WriteContext ctx, ProjectId project, String ingestId) {
        ctx.pinProject(rows, project);
        authorizeUpload(ctx, project);
        milestones.requireEnabled(project.value());
        TestIngestRepository.Ingest file = ingests.find(ingestId)
                .filter(i -> Objects.equals(i.projectId(), project.value())
                        && Objects.equals(i.createdBy(), ctx.author().value()) && i.runId() != null)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), file.milestoneId(), null);
        if (ctx.ci() != null) {
            ctx.ci().requireMilestone(milestone.id());
        }
        TestRunRepository.Run run = runs.run(Objects.requireNonNull(file.runId())).orElseThrow();
        if (run.state() == TestRunState.PUBLISHED) {
            TestTally tally = TestTally.of(standings.of(project.value(), milestone.id()).values());
            return result(ctx, project, milestone, run, true, tally, null, room.answer(file));
        }
        if (run.state() != TestRunState.SEALED || file.state() != TestIngestState.STAGED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE,
                    file.state() == TestIngestState.STAGED ? run.state().name() : file.state().name());
        }
        if (runs.shards(run.id()) != run.expectedShards()) {
            throw new IllegalStateException("a sealed run lacks shards: " + run.id());
        }
        // the results were checked before the lock: a case may have been retired, unlinked or switched off since
        runs.caseNotInMilestone(project.value(), milestone.id(), run.id()).ifPresent(caseId -> {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_CASE_NOT_IN_MILESTONE, caseId);
        });
        TestRunRepository.Summary summary = runs.ensureSummary(project.value(), milestone.id());
        milestonePin.pin(project.value(), milestone.id());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        TestRunRepository.Tally counts = runs.tally(run.id());
        long seq = runs.nextPublishSeq(summary);
        runs.publish(run, seq, counts.pass(), counts.fail(), counts.error(), counts.skip(), counts.flaky(), now);
        runs.applyRun(project.value(), milestone.id(), run, seq, now);
        ingests.markParsed(file.id(), IngestLimits.PARSER_VERSION, now.plus(limits.retention()));
        TestTally tally = standings.refreshSummary(project.value(), milestone.id());
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("run_key", null, run.runKey())
                .with("environment", null, run.environment())
                .with("file_sha256", null, file.fileSha256())
                .with("file_format", null, file.format().name())
                .with("results", null, Integer.toString(counts.total()))
                .with("pass", null, Integer.toString(counts.pass()))
                .with("fail", null, Integer.toString(counts.fail()))
                .with("error", null, Integer.toString(counts.error()))
                .with("skip", null, Integer.toString(counts.skip()))
                .with("flaky", null, Integer.toString(counts.flaky()));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_RUN, run.id(),
                HistoryOp.CREATE, changes).withOwner(run.id()).withProject(project.value()).ofMilestone(run.milestoneId()));
        TestRunRepository.Run published = new TestRunRepository.Run(run.id(), run.projectId(), run.milestoneId(),
                run.runNo(), run.runKey(), run.paramsSha256(), run.environment(), run.source(),
                run.ciSubject(), run.ciRef(), run.ciCommit(), run.expectedShards(), TestRunState.PUBLISHED, seq,
                counts.pass(), counts.fail(), counts.error(), counts.skip(), counts.flaky(), run.createdBy(),
                run.createdAt(), now, run.version() + 1);
        TestResultsResult.Upload parsed = new TestResultsResult.Upload(file.id(), file.byteSize(), file.fileSha256(),
                file.format().name(), file.byteSize(), TestIngestState.PARSED.name(), null);
        return result(ctx, project, milestone, published, false, tally, historyId, parsed);
    }

    /** The {@code ingest_id} of a call that publishes a file. */
    static String ingestId(@Nullable String given) {
        String id = VisibleText.text("ingest_id", given, false, true);
        if (id == null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.REQUIRED);
        }
        return id;
    }

    /** The file as {@code upload} declares it: 1 byte to the largest file, a SHA-256, and a format of results. */
    static Upload upload(TestResultsCommand.UploadInput input) {
        if (input.size() == null || input.size() < 1 || input.size() > IngestLimits.MAX_FILE_BYTES) {
            throw ValidationException.invalid("upload.size", ValidationReason.OUT_OF_RANGE, "1",
                    Long.toString(IngestLimits.MAX_FILE_BYTES));
        }
        String given = VisibleText.text("upload.sha256", input.sha256(), false, true);
        if (given == null) {
            throw ValidationException.invalid("upload.sha256", ValidationReason.REQUIRED);
        }
        Sha256 sha;
        try {
            sha = Sha256.of(given);
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("upload.sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, invalid, "64");
        }
        TestIngestFormat format = Tokens.parse("upload.format", input.format(),
                new TestIngestFormat[] {TestIngestFormat.JUNIT_XML, TestIngestFormat.TEST_NDJSON});
        return new Upload(input.size(), sha, format);
    }

    /** The digest of a file of results and the environment, so the same upload sent again is recognized. */
    static String uploadDigest(Upload upload, @Nullable String environment) {
        StringBuilder text = new StringBuilder();
        TestResultRows.appendField(text, "upload");
        TestResultRows.appendField(text, upload.format().name());
        TestResultRows.appendField(text, Long.toString(upload.size()));
        TestResultRows.appendField(text, upload.sha256().hex());
        TestResultRows.appendField(text, "environment");
        TestResultRows.appendField(text, environment);
        return TestResultRows.digest(text);
    }

    /**
     * Resolves inline results against active cases linked to the milestone ({@link TestResultRows}, the rules of every way a run
     * is sent); a refused result is the validation failure of its place in {@code results}.
     */
    private List<CaseResult> resolve(String project, String milestoneId, List<CaseResult> entries) {
        return switch (resultRows.resolve(project, milestoneId, entries)) {
            case TestResultRows.Resolved resolved -> resolved.rows();
            case TestResultRows.NotInPlan refused -> throw ValidationException.invalid("results[" + refused.index() + "]",
                    ValidationReason.TEST_CASE_NOT_IN_MILESTONE, entries.get(refused.index()).caseId());
            case TestResultRows.ListedTwice refused ->
                throw ValidationException.invalid("results", ValidationReason.LISTED_TWICE, refused.caseId());
        };
    }

    private static int count(List<CaseResult> results, TestOutcome outcome) {
        return (int) results.stream().filter(r -> r.result().outcome() == outcome).count();
    }

    /** A run of a CI credential is CI, an OAuth client is OAUTH, and any other author is LOCAL. */
    static TestRunSource source(AuthorId author) {
        if (AuthorId.isCiSessionId(author.value())) {
            return TestRunSource.CI;
        }
        return author.value().startsWith(AuthorId.OAUTH_PREFIX) ? TestRunSource.OAUTH : TestRunSource.LOCAL;
    }

    private static List<CaseResult> entries(@Nullable List<TestResultsCommand.@Nullable ResultInput> input) {
        if (input == null || input.isEmpty() || input.size() > MAX_RESULTS) {
            throw ValidationException.invalid("results", ValidationReason.MUST_HOLD_ITEMS, "1",
                    Integer.toString(MAX_RESULTS));
        }
        List<CaseResult> out = new ArrayList<>(input.size());
        for (int i = 0; i < input.size(); i++) {
            TestResultsCommand.ResultInput r = input.get(i);
            String path = "results[" + i + "]";
            if (r == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            String number = VisibleText.text(path + ".case_id", r.caseId(), false, true);
            if (number == null) {
                throw ValidationException.invalid(path + ".case_id", ValidationReason.REQUIRED);
            }
            String caseId = TestCaseId.of(number).value();
            TestOutcome outcome = Tokens.parse(path + ".outcome", r.outcome(), TestOutcome.values());
            boolean flaky = flaky(path, r.flaky(), outcome);
            int attempts = r.attempts() == null ? (flaky ? 2 : 1) : r.attempts();
            if (attempts < 1 || attempts > TestCaseResult.MAX_ATTEMPTS || (flaky && attempts < 2)) {
                throw ValidationException.invalid(path + ".attempts", ValidationReason.OUT_OF_RANGE,
                        flaky ? "2" : "1", Integer.toString(TestCaseResult.MAX_ATTEMPTS));
            }
            Long duration = duration(path, r.durationMs());
            String message = ResultMessage.of(r.message());
            out.add(new CaseResult(caseId, r.parts() == null || r.parts().isEmpty()
                    ? TestCaseResult.single(null, outcome, flaky, attempts, duration, message)
                    : withParts(path + ".parts", outcome, flaky, attempts, duration, message, r.parts())));
        }
        return List.copyOf(out);
    }

    private static TestCaseResult withParts(String path, TestOutcome outcome, boolean flaky, int attempts,
            @Nullable Long duration, @Nullable String message, List<TestResultsCommand.@Nullable PartInput> input) {
        if (input.size() > TestCaseResult.MAX_PARTS) {
            throw ValidationException.invalid(path, ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(TestCaseResult.MAX_PARTS));
        }
        List<TestResultPart> parts = new ArrayList<>(input.size());
        for (int i = 0; i < input.size(); i++) {
            TestResultsCommand.PartInput p = input.get(i);
            String at = path + "[" + i + "]";
            if (p == null) {
                throw ValidationException.invalid(at, ValidationReason.REQUIRED);
            }
            String variant = VisibleText.isBlank(at + ".variant", p.variant()) ? null : p.variant();
            if (variant != null && TestNames.isInvalidLabel(variant)) {
                throw ValidationException.invalid(at + ".variant", ValidationReason.MUST_MATCH, TestNames.LABEL_FORMAT);
            }
            String name = VisibleText.clipped(p.name(), false, Integer.MAX_VALUE) == null ? null : TestNames.clean(p.name());
            TestOutcome partOutcome = Tokens.parse(at + ".outcome", p.outcome(), TestOutcome.values());
            parts.add(new TestResultPart(variant, name, partOutcome, flaky(at, p.flaky(), partOutcome),
                    duration(at, p.durationMs()), ResultMessage.of(p.message(), ResultMessage.MAX_PART_CHARS)));
        }
        try {
            return new TestCaseResult(outcome, flaky, attempts, duration, message, parts.size(), parts);
        } catch (IllegalArgumentException contradiction) {
            throw ValidationException.invalid(path, ValidationReason.TEST_PARTS_DIFFER, contradiction);
        }
    }

    private static boolean flaky(String path, @Nullable Boolean given, TestOutcome outcome) {
        boolean flaky = Boolean.TRUE.equals(given);
        if (flaky && outcome != TestOutcome.PASS) {
            throw ValidationException.invalid(path + ".flaky", ValidationReason.EXISTS_ONLY_FOR, TestOutcome.PASS.name());
        }
        return flaky;
    }

    private static @Nullable Long duration(String path, @Nullable Long durationMs) {
        if (durationMs != null && durationMs < 0) {
            throw ValidationException.invalid(path + ".duration_ms", ValidationReason.OUT_OF_RANGE, "0",
                    Long.toString(Long.MAX_VALUE));
        }
        return durationMs;
    }
}
