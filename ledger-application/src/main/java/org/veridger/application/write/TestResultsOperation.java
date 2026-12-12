// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Component;

/**
 * Records a run of test cases with its results written inline and publishes it at once. The run is bound to the head revision
 * of the plan of the milestone; every case must be a member of it. Publishing takes the next publication sequence of the
 * milestone, moves the state of each case of the run (unless a later publication wrote it), counts the summary of the milestone
 * again and writes one history row of entity {@code test_run}.
 *
 * <p>Locks: the row of the project, then the grant {@code test_upload} of the project.
 */
@Component
public class TestResultsOperation extends WriteOperation<TestResultsCommand, TestResultsResult> {

    /** The most results of a run written inline; a larger run is sent in bulk by the command line client. */
    public static final int MAX_RESULTS = 200;
    /** The most characters of the message of a result. */
    public static final int MAX_MESSAGE = 2000;
    /** The most characters of a run key and of an environment. */
    public static final int MAX_RUN_KEY = 128;
    public static final int MAX_ENVIRONMENT = 500;

    private final WriteGate gate;
    private final Rows rows;
    private final IdAllocator ids;
    private final TestMilestones milestones;
    private final TestPlanRepository plans;
    private final TestRunRepository runs;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    public TestResultsOperation(WriteGate gate, ReceiptService receipts, Rows rows, IdAllocator ids,
            TestMilestones milestones, TestPlanRepository plans, TestRunRepository runs, TestStandings standings,
            HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.TEST_RESULTS, TestResultsResult.class);
        this.gate = gate;
        this.rows = rows;
        this.ids = ids;
        this.milestones = milestones;
        this.plans = plans;
        this.runs = runs;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** One result as validated: the case named by id or by key. */
    record Entry(String caseId, TestCaseKey key, TestOutcome outcome, boolean flaky, int attempts, Long durationMs,
            String message) {

        String ref() {
            return caseId != null ? caseId : key.value();
        }
    }

    @Override
    protected Lookup resolve(TestResultsCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(),
                Scope.TEST_UPLOAD)));
    }

    @Override
    protected Prepared<TestResultsResult> prepare(TestResultsCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        List<Entry> entries = entries(c.results());
        String runKey = TestSyncOperation.limited("run_key", c.runKey(), MAX_RUN_KEY);
        String environment = TestSyncOperation.limited("environment", c.environment(), MAX_ENVIRONMENT);
        String params = paramsDigest(entries, environment);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("milestone_id", c.milestoneId()).text("milestone", c.milestone()).text("run_key", runKey)
                .text("environment", environment).text("results_sha256", params);
        return new Prepared<>(payload, ctx -> execute(ctx, project, c, entries, runKey, environment, params));
    }

    private TestResultsResult execute(WriteContext ctx, ProjectId project, TestResultsCommand c, List<Entry> entries,
            String givenKey, String environment, String params) {
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_UPLOAD)));
        milestones.requireEnabled(project.value());
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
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
        TestPlanRepository.Head head = plans.head(project.value(), milestone.id()).filter(h -> h.headRevId() != null)
                .orElseThrow(() -> ValidationException.invalid("milestone_id", ValidationReason.TEST_PLAN_MISSING));
        List<TestRunRepository.Result> results = resolve(project.value(), head.headRevId(), entries);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long runNo = ids.nextTestRunNo(row.code());
        String runId = TestRunId.of(row.code(), runNo).value();
        int pass = count(results, TestOutcome.PASS);
        int fail = count(results, TestOutcome.FAIL);
        int error = count(results, TestOutcome.ERROR);
        int skip = count(results, TestOutcome.SKIP);
        int flaky = (int) results.stream().filter(TestRunRepository.Result::flaky).count();
        TestRunRepository.Run open = new TestRunRepository.Run(runId, project.value(), milestone.id(), runNo,
                head.headRevId(), runKey, params, environment, source(ctx.author()), null, null, null, 1,
                TestRunState.OPEN, null, 0, 0, 0, 0, 0, ctx.author().value(), now, null, 0);
        runs.insertRun(open);
        runs.insertShard(runId, 1, params, results.size(), ctx.author().value(), now);
        runs.insertResults(runId, results);
        long seq = plans.nextPublishSeq(head);
        runs.publish(open, seq, pass, fail, error, skip, flaky, now);
        runs.applyResults(project.value(), milestone.id(), open, results, seq, now);
        TestTally tally = standings.refreshSummary(project.value(), milestone.id());
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("revision", null, head.headRevId())
                .with("run_key", null, runKey)
                .with("environment", null, environment)
                .with("results", null, Integer.toString(results.size()))
                .with("pass", null, Integer.toString(pass))
                .with("fail", null, Integer.toString(fail))
                .with("error", null, Integer.toString(error))
                .with("skip", null, Integer.toString(skip))
                .with("flaky", null, Integer.toString(flaky));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_RUN, runId, HistoryOp.CREATE,
                changes).withOwner(runId).withProject(project.value()));
        TestRunRepository.Run published = new TestRunRepository.Run(runId, project.value(), milestone.id(), runNo,
                head.headRevId(), runKey, params, environment, open.source(), null, null, null, 1, TestRunState.PUBLISHED,
                seq, pass, fail, error, skip, flaky, ctx.author().value(), now, now, 1);
        return result(ctx, project, milestone, published, false, tally, historyId);
    }

    private static TestResultsResult result(WriteContext ctx, ProjectId project, TestMilestones.Milestone milestone,
            TestRunRepository.Run run, boolean replayed, TestTally tally, Long historyId) {
        return new TestResultsResult(WriteStatus.COMMITTED, project.value(), milestone.id(), run.id(), run.runKey(),
                run.planRevId(), replayed, run.pass(), run.fail(), run.error(), run.skip(), run.flaky(), tally.members(),
                tally.met() + tally.waived(), tally.unmet(), historyId, ctx.author().value(), ctx.login());
    }

    /** The results with their cases resolved against the members of the head revision. */
    private List<TestRunRepository.Result> resolve(String project, String headRevId, List<Entry> entries) {
        Map<String, String> byKey = new HashMap<>();
        List<String> hashes = entries.stream().filter(e -> e.caseId() == null).map(e -> e.key().hash()).toList();
        plans.casesByHash(project, hashes).values().forEach(k -> byKey.put(k.caseKey(), k.id()));
        List<String> caseIds = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            caseIds.add(e.caseId() != null ? e.caseId() : byKey.get(e.key().value()));
        }
        Map<String, TestPlanRepository.Member> members = plans.membersAmong(headRevId,
                caseIds.stream().filter(Objects::nonNull).toList());
        List<TestRunRepository.Result> out = new ArrayList<>(entries.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            String id = caseIds.get(i);
            if (id == null || !members.containsKey(id)) {
                throw ValidationException.invalid("results[" + i + "]", ValidationReason.TEST_CASE_NOT_IN_PLAN, e.ref());
            }
            if (!seen.add(id)) {
                throw ValidationException.invalid("results", ValidationReason.LISTED_TWICE, id);
            }
            out.add(new TestRunRepository.Result(id, 1, e.outcome(), e.flaky(), e.attempts(), e.durationMs(), e.message()));
        }
        out.sort(Comparator.comparing(TestRunRepository.Result::caseId));
        return out;
    }

    private static int count(List<TestRunRepository.Result> results, TestOutcome outcome) {
        return (int) results.stream().filter(r -> r.outcome() == outcome).count();
    }

    /** A run of an author of an OAuth client is an OAUTH run; any other author writes a LOCAL run. */
    static TestRunSource source(AuthorId author) {
        return author.value().startsWith(AuthorId.OAUTH_PREFIX) ? TestRunSource.OAUTH : TestRunSource.LOCAL;
    }

    /** The digest of the results and the environment, in the order given, so the same run sent again is recognized. */
    static String paramsDigest(List<Entry> entries, String environment) {
        StringBuilder text = new StringBuilder("environment\u0000").append(Objects.toString(environment, "")).append('\n');
        for (Entry e : entries) {
            text.append(e.ref()).append('\u0000').append(e.outcome().name()).append('\u0000').append(e.flaky() ? '1' : '0')
                    .append('\u0000').append(e.attempts()).append('\u0000').append(Objects.toString(e.durationMs(), ""))
                    .append('\u0000').append(Objects.toString(e.message(), "")).append('\n');
        }
        return Sha256.ofText(text.toString()).hex();
    }

    private static List<Entry> entries(List<TestResultsCommand.ResultInput> input) {
        if (input == null || input.isEmpty() || input.size() > MAX_RESULTS) {
            throw ValidationException.invalid("results", ValidationReason.MUST_HOLD_ITEMS, "1",
                    Integer.toString(MAX_RESULTS));
        }
        List<Entry> out = new ArrayList<>(input.size());
        for (int i = 0; i < input.size(); i++) {
            TestResultsCommand.ResultInput r = input.get(i);
            String path = "results[" + i + "]";
            if (r == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            String caseId = null;
            TestCaseKey key = null;
            if (r.caseId() != null && !r.caseId().isBlank()) {
                caseId = TestCaseId.of(r.caseId().strip()).value();
            } else {
                key = TestCaseKey.of(r.key(), path + ".key");
            }
            TestOutcome outcome = Tokens.parse(path + ".outcome", r.outcome(), TestOutcome.values());
            boolean flaky = Boolean.TRUE.equals(r.flaky());
            if (flaky && outcome != TestOutcome.PASS) {
                throw ValidationException.invalid(path + ".flaky", ValidationReason.EXISTS_ONLY_FOR, "PASS");
            }
            int attempts = r.attempts() == null ? (flaky ? 2 : 1) : r.attempts();
            if (attempts < 1 || attempts > 100 || (flaky && attempts < 2)) {
                throw ValidationException.invalid(path + ".attempts", ValidationReason.OUT_OF_RANGE,
                        flaky ? "2" : "1", "100");
            }
            Long duration = r.durationMs();
            if (duration != null && duration < 0) {
                throw ValidationException.invalid(path + ".duration_ms", ValidationReason.OUT_OF_RANGE, "0",
                        Long.toString(Long.MAX_VALUE));
            }
            String message = TestSyncOperation.limited(path + ".message", r.message(), MAX_MESSAGE);
            out.add(new Entry(caseId, key, outcome, flaky, attempts, duration, message));
        }
        return List.copyOf(out);
    }
}
