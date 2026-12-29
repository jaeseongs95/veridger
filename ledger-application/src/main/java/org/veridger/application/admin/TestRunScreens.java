// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.application.tests.CoverageReads.MilestoneCoverage;
import org.veridger.application.tests.CoverageReads;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/** The runs of the tests for the admin web: those of a milestone, and one run with its results. */
@Service
@Transactional
@RequiredArgsConstructor
public class TestRunScreens {

    /** Which runs of a milestone a page shows; {@code cursor} is where it starts. */
    public record RunListRequest(String project, String milestoneId, @Nullable String state, @Nullable String source,
            int limit, @Nullable String cursor) {
    }

    /** Request parameters for {@code GET /tests/runs/{id}}. */
    public record RunDetailRequest(@Nullable String id, boolean unmetOnly, @Nullable String outcome,
            @Nullable String q, int limit, @Nullable String cursor) {
    }

    /** Upload/parse failure details attached to a {@code FAILED_IMPORT} test run. */
    public record IngestErrorView(String ingestId, String format, String state, @Nullable Long errorLine,
            @Nullable String errorText) {
    }

    /** One test run row. */
    public record RunItemView(String id, long runNo, String milestoneId, String milestoneName,
            String runKey, @Nullable String environment, String source, @Nullable String ciSubject,
            @Nullable String ciRef, @Nullable String ciCommit,
            int expectedShards, String state, int pass, int fail, int error, int skip, int flaky, String createdBy,
            Instant createdAt, @Nullable Instant publishedAt, @Nullable IngestErrorView ingestError,
            boolean ciGateExcluded) {
    }

    /** One recorded shard on a run detail page. */
    public record ShardView(int shardNo, String payloadSha256, int rowCount) {
    }

    /** What the test of a case gave for one set of values or one environment. */
    public record ResultPartView(@Nullable String variant, @Nullable String name, String outcome, boolean flaky,
            @Nullable Long durationMs, @Nullable String message) {
    }

    /**
     * One test result row on a run detail page. {@code partCount} counts every part of the result; {@code parts} are those that
     * are kept, the gravest first, and are empty when the test gave one result that names neither values nor an environment.
     */
    public record RunResultView(String caseId, @Nullable String kindCode, String title, int shardNo, String outcome,
            boolean flaky, int attempts, @Nullable Long durationMs, @Nullable String message, int partCount,
            List<ResultPartView> parts) {
    }

    private record RunsFilter(String list, String project, @Nullable String milestoneId, @Nullable String state, @Nullable String source) {
    }

    private record RunResultsFilter(String list, String runId, boolean unmetOnly, @Nullable String outcome, @Nullable String q) {
    }

    /** The groups of the results of a run page, the gravest first; a pass on a retry stands before the other passes. */
    private enum ResultGroup {
        ERROR(TestOutcome.ERROR, null), FAIL(TestOutcome.FAIL, null), SKIP(TestOutcome.SKIP, null),
        FLAKY(TestOutcome.PASS, true), PASS(TestOutcome.PASS, false);

        private final TestOutcome outcome;
        private final @Nullable Boolean flaky;

        ResultGroup(TestOutcome outcome, @Nullable Boolean flaky) {
            this.outcome = outcome;
            this.flaky = flaky;
        }

        /** The group that a cursor names; a cursor is not signed, so another name is a damaged cursor. */
        static ResultGroup of(@Nullable String name) {
            return Arrays.stream(values()).filter(group -> Objects.equals(group.name(), name)).findFirst()
                    .orElseThrow(() -> ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED));
        }
    }

    private record Ranked(ResultGroup group, TestRunRepository.Result result) {
    }

    private final ChoiceLists choices;
    private final MilestoneRepository milestoneRepo;
    private final ProjectAttributeService attributes;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestIngestRepository ingests;
    private final CoverageReads coverages;
    private final Cursors cursors;

    /** The runs of a milestone, the newest first, with how many it has in all ({@code matchingCount}). */
    @Transactional(readOnly = true)
    public Page<RunItemView> milestoneRuns(RunListRequest req) {
        String project = req.project();
        String milestoneId = req.milestoneId();
        TestRunState state = parseRunState(req.state());
        TestRunSource source = parseRunSource(req.source());

        RunsFilter key = new RunsFilter("runs", project, milestoneId, state == null ? null : state.name(),
                source == null ? null : source.name());
        long beforeNo = cursors.decode(req.cursor(), PageCursor.Kind.TESTS, key).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<TestRunRepository.Run> found = runs.runPage(project, milestoneId, state, source, beforeNo,
                req.limit() + 1);
        boolean truncated = found.size() > req.limit();
        List<TestRunRepository.Run> slice = truncated ? found.subList(0, req.limit()) : found;
        String nextCursor = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null,
                Long.toString(slice.getLast().runNo())) : null;

        List<String> failedRunIds = slice.stream().filter(r -> r.state() == TestRunState.FAILED_IMPORT)
                .map(TestRunRepository.Run::id).toList();
        Map<String, TestIngestRepository.Ingest> ingestByRun = failedRunIds.isEmpty() ? Map.of()
                : ingests.latestOfRuns(project, failedRunIds);
        boolean ciGateOff = isCiGateOff(project);
        Map<String, String> names = milestoneRepo.names(List.of(milestoneId));
        List<RunItemView> items = slice.stream()
                .map(r -> runView(r, names, ingestByRun.get(r.id()), ciGateOff)).toList();
        return new Page<>(items, truncated, nextCursor, runs.runCount(project, milestoneId, state, source));
    }

    /** How many runs the milestone has. */
    @Transactional(readOnly = true)
    public long milestoneRunCount(String project, String milestoneId) {
        return runs.runCount(project, milestoneId, null, null);
    }

    /** The code coverage of a milestone, or null when it has none and the project asks for none. */
    @Transactional(readOnly = true)
    public @Nullable MilestoneCoverage milestoneCoverage(String project, String milestoneId) {
        return coverages.ofMilestone(project, milestoneId);
    }

    /** Single test run detail ({@code GET /tests/runs/{id}}) with shards, ingest error, and keyset-paged results. */
    @Transactional(readOnly = true)
    public PageModel runDetail(RunDetailRequest req) {
        String runId = TestRunId.of(req.id() == null ? null : VisibleText.token(req.id())).value();
        TestRunRepository.Run run = runs.run(runId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_run", runId)));
        TestOutcome outcome = parseOutcome(req.outcome());
        String q = TestScreens.cleanQuery(req.q());
        Map<String, String> milestoneNames = milestoneRepo.names(List.of(run.milestoneId()));
        Optional<TestIngestRepository.Ingest> ingestOpt = ingests.ofRun(run.projectId(), runId);
        TestIngestRepository.Ingest ingest = ingestOpt.isPresent() ? ingestOpt.orElseThrow() : null;
        RunItemView runView = runView(run, milestoneNames, ingest, isCiGateOff(run.projectId()));

        List<ShardView> shards = runs.shardsOf(runId).stream()
                .map(s -> new ShardView(s.shardNo(), s.payloadSha256(), s.rowCount())).toList();

        RunResultsFilter key = new RunResultsFilter("run_results", runId, req.unmetOnly(),
                outcome == null ? null : outcome.name(), q);
        Cursors.Position from = cursors.decode(req.cursor(), PageCursor.Kind.TESTS, key).orElse(null);
        List<Ranked> rawResults = gravestFirst(runId, from, req.unmetOnly(), outcome, q, req.limit() + 1);
        boolean truncated = rawResults.size() > req.limit();
        List<Ranked> kept = truncated ? rawResults.subList(0, req.limit()) : rawResults;
        List<TestRunRepository.Result> slice = kept.stream().map(Ranked::result).toList();
        String nextCursor = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, kept.getLast().group().name(),
                kept.getLast().result().caseId()) : null;
        List<String> caseIds = slice.stream().map(TestRunRepository.Result::caseId).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(caseIds);
        Map<String, TestCaseResult> results = runs.resultsAmong(runId, caseIds);
        List<RunResultView> resultViews = slice.stream().map(r -> {
            TestCaseRepository.Case c = cases.get(r.caseId());
            TestCaseResult result = results.get(r.caseId());
            return new RunResultView(r.caseId(), c == null ? null : c.kindCode(),
                    c == null ? r.caseId() : c.title(), r.shardNo(), result.outcome().name(), result.flaky(),
                    result.attempts(), result.durationMs(), result.message(), result.partCount(), partViews(result));
        }).toList();

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("run", runView);
        model.put("projectId", run.projectId());
        model.put("projectName", choices.projectName(run.projectId()));
        model.put("shards", shards);
        model.put("coverage", coverages.ofRuns(List.of(runId)).get(runId));
        model.put("outcomes", List.of(TestOutcome.values()));
        model.put("resultsPage", new Page<>(resultViews, truncated, nextCursor)
                .withMatchingCount(runs.resultCount(runId, req.unmetOnly(), outcome, q)));
        return PageModel.of(model);
    }

    /**
     * The results of a run from the group that needs work most on, each group in the order of the case numbers, so that the
     * first page holds the gravest of the whole run. The page starts after the case of {@code from} within its group.
     */
    private List<Ranked> gravestFirst(String runId, Cursors.@Nullable Position from, boolean unmetOnly,
            @Nullable TestOutcome outcome, @Nullable String q, int limit) {
        ResultGroup start = from == null ? ResultGroup.ERROR : ResultGroup.of(from.sortKey());
        List<Ranked> rows = new ArrayList<>();
        for (ResultGroup group : ResultGroup.values()) {
            if (rows.size() >= limit || group.compareTo(start) < 0 || (outcome != null && group.outcome != outcome)
                    || (unmetOnly && group.outcome == TestOutcome.PASS)) {
                continue;
            }
            String after = from != null && group == start ? from.id() : "";
            int rest = limit - rows.size();
            List<TestRunRepository.Result> found = group.flaky == null
                    ? runs.resultPage(runId, after, unmetOnly, group.outcome, q, rest)
                    : runs.resultPage(runId, after, unmetOnly, group.outcome, group.flaky, q, rest);
            found.forEach(result -> rows.add(new Ranked(group, result)));
        }
        return rows;
    }

    private boolean isCiGateOff(String project) {
        ProjectAttributes attrs = attributes.of(project);
        return attrs.definition("test_ci_gate").isPresent() && !attrs.flag("test_ci_gate");
    }

    private static List<ResultPartView> partViews(TestCaseResult result) {
        TestResultPart first = result.parts().getFirst();
        if (result.partCount() == 1 && first.variant() == null && first.name() == null) {
            return List.of();
        }
        return result.parts().stream().map(part -> new ResultPartView(part.variant(), part.name(),
                part.outcome().name(), part.flaky(), part.durationMs(), part.message())).toList();
    }

    private static RunItemView runView(TestRunRepository.Run r, Map<String, String> milestoneNames,
            TestIngestRepository.@Nullable Ingest ingest, boolean ciGateOff) {
        IngestErrorView error = ingest != null && (r.state() == TestRunState.FAILED_IMPORT || ingest.errorText() != null)
                ? new IngestErrorView(ingest.id(), ingest.format().name(), ingest.state().name(), ingest.errorLine(),
                        ingest.errorText())
                : null;
        boolean excluded = ciGateOff && r.source() == TestRunSource.CI;
        return new RunItemView(r.id(), r.runNo(), r.milestoneId(),
                milestoneNames.getOrDefault(r.milestoneId(), r.milestoneId()), r.runKey(),
                r.environment(), r.source().name(), r.ciSubject(), r.ciRef(), r.ciCommit(), r.expectedShards(),
                r.state().name(), r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(),
                r.publishedAt(), error, excluded);
    }

    private static @Nullable TestRunState parseRunState(@Nullable String raw) {
        if (VisibleText.token(raw).isEmpty()) {
            return null;
        }
        return Tokens.parse("state", raw, TestRunState.values());
    }

    private static @Nullable TestRunSource parseRunSource(@Nullable String raw) {
        if (VisibleText.token(raw).isEmpty()) {
            return null;
        }
        return Tokens.parse("source", raw, TestRunSource.values());
    }

    static @Nullable TestOutcome parseOutcome(@Nullable String raw) {
        if (VisibleText.token(raw).isEmpty()) {
            return null;
        }
        return Tokens.parse("outcome", raw, TestOutcome.values());
    }
}
