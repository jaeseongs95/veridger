// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.testformat.IngestLimits;
import org.veridger.testformat.ResultMessage;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.testformat.TestNames;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestRunRepository.CaseResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseId;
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

    private final TestMilestones milestones;
    private final CaseMilestones caseMilestones;
    private final TestRunRepository runs;
    private final TestRuns testRuns;
    private final TestIngestRoom room;
    private final WorkRuleAckGate workRuleAckGate;
    private final TestResultRows resultRows;

    TestResultsOperation(WriteTools tools, TestMilestones milestones, CaseMilestones caseMilestones, TestRunRepository runs,
            TestRuns testRuns, TestIngestRoom room, WorkRuleAckGate workRuleAckGate, TestResultRows resultRows) {
        super(tools, ReceiptOperation.TEST_RESULTS, TestResultsResult.class);
        this.milestones = milestones;
        this.caseMilestones = caseMilestones;
        this.runs = runs;
        this.testRuns = testRuns;
        this.room = room;
        this.workRuleAckGate = workRuleAckGate;
        this.resultRows = resultRows;
    }

    @Override
    protected boolean enforceRulesAck() {
        return false;
    }

    private void authorizeUpload(WriteContext ctx, ProjectId project) {
        authorize(ctx, List.of(new Target(project, Scope.TEST_UPLOAD)));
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
        ctx.pinProject(rows(), project);
        Project row = rows().project(project);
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
                TestTally tally = testRuns.tally(project.value(), milestone.id());
                return result(ctx, project, milestone, run, true, tally, null);
            }
        }
        TestRunRepository.Summary held = caseMilestones.holdForResults(project.value(), milestone.id());
        List<CaseResult> results = resolve(project.value(), milestone.id(), entries);
        Instant now = now();
        String runId = testRuns.open(ctx, row, milestone.id(), runKey, params, environment, now).id();
        runs.addShard(runId, new TestRunRepository.Shard(1, params, results.size()), results, ctx.author().value(), now);
        TestRunRepository.Tally counts = new TestRunRepository.Tally(count(results, TestOutcome.PASS),
                count(results, TestOutcome.FAIL), count(results, TestOutcome.ERROR), count(results, TestOutcome.SKIP),
                (int) results.stream().filter(r -> r.result().flaky()).count());
        // the shard moved the version of the run on
        TestRunRepository.Run open = runs.run(runId).orElseThrow();
        TestRuns.Published published = testRuns.publish(ctx, milestone, held, open, counts, null, now);
        return result(ctx, project, milestone, published.run(), false, published.tally(), published.historyId());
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
                tally.met(), tally.unmet(), historyId, ctx.author().value(), ctx.login(),
                run.state().name(), upload);
    }

    private TestResultsResult begin(WriteContext ctx, ProjectId project, TestResultsCommand c, Upload upload,
            @Nullable String givenKey, @Nullable String environment, String params) {
        ctx.pinProject(rows(), project);
        Project row = rows().project(project);
        authorizeUpload(ctx, project);
        milestones.requireEnabled(project.value());
        room.requireStore();
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
        if (ctx.ci() != null) {
            ctx.ci().requireMilestone(milestone.id());
        }
        caseMilestones.holdForResults(project.value(), milestone.id());
        Instant now = now();
        String runKey = givenKey != null ? givenKey : UUID.randomUUID().toString();
        TestRunRepository.Run reopened = null;
        if (givenKey != null) {
            var known = runs.runByKey(project.value(), givenKey);
            if (known.isPresent()) {
                TestRunRepository.Run run = known.orElseThrow();
                if (!Objects.equals(run.milestoneId(), milestone.id())) {
                    throw ValidationException.invalid("run_key", ValidationReason.TEST_RUN_KEY_REUSED, run.id());
                }
                var file = room.ofRun(project.value(), run.id());
                boolean sameFile = file.isPresent() && Objects.equals(run.paramsSha256(), params)
                        && Objects.equals(file.orElseThrow().createdBy(), ctx.author().value());
                switch (run.state()) {
                    case PUBLISHED, OPEN, SEALED -> {
                        if (!sameFile || file.orElseThrow().state() == TestIngestState.FAILED
                                || file.orElseThrow().state() == TestIngestState.PURGED
                                        && run.state() != TestRunState.PUBLISHED) {
                            throw ValidationException.invalid("run_key", ValidationReason.TEST_RUN_KEY_REUSED, run.id());
                        }
                        TestTally tally = testRuns.tally(project.value(), milestone.id());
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
        TestRunRepository.Run open;
        if (reopened != null) {
            if (!runs.reopen(reopened, params, environment)) {
                throw new IllegalStateException("the run changed under its project lock: " + reopened.id());
            }
            open = runs.run(reopened.id()).orElseThrow();
        } else {
            open = testRuns.open(ctx, row, milestone.id(), runKey, params, environment, now);
        }
        TestIngestRepository.Ingest file = room.stage(project.value(), ctx.author().value(), upload,
                new TestIngestRoom.Destination(milestone.id(), open.id(), null), now);
        TestTally tally = testRuns.tally(project.value(), milestone.id());
        return result(ctx, project, milestone, open, false, tally, null, room.answer(file));
    }

    private TestResultsResult publishIngest(WriteContext ctx, ProjectId project, String ingestId) {
        ctx.pinProject(rows(), project);
        authorizeUpload(ctx, project);
        milestones.requireEnabled(project.value());
        TestIngestRepository.Ingest file = room.require(project.value(), ctx.author().value(), ingestId, true);
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), file.milestoneId(), null);
        if (ctx.ci() != null) {
            ctx.ci().requireMilestone(milestone.id());
        }
        TestRunRepository.Run run = runs.run(Objects.requireNonNull(file.runId())).orElseThrow();
        if (run.state() == TestRunState.PUBLISHED) {
            TestTally tally = testRuns.tally(project.value(), milestone.id());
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
        TestRunRepository.Summary held = caseMilestones.hold(project.value(), milestone.id());
        Instant now = now();
        TestRuns.Published published = testRuns.publish(ctx, milestone, held, run, runs.tally(run.id()), file, now);
        return result(ctx, project, milestone, published.run(), false, published.tally(), published.historyId(),
                room.parsed(file, now));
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
