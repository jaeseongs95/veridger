// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestView;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestPlanRevId;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;

/**
 * Reads the test cases of a project for {@code ledger_tests}: the catalog, a revision of the plan of a milestone with where the
 * milestone stands, the differences of a revision, the runs of a milestone, one run with its results, and the cases of the head
 * that do not count yet. Lists are paged by a cursor in a fixed order.
 */
@Service
@Transactional(readOnly = true)
public class TestReadService {

    private static final int MAX_CONTAINS = 200;

    /** What the caller asks, as given (null: not given). {@code id} names a revision or a run. */
    public record Query(String project, String milestoneId, String milestone, String view, String id, String contains,
            Boolean unmetOnly, Integer maxRows, String cursor) {
    }

    /** One case of the catalog; {@code tags} in order. */
    public record CaseRow(String id, String key, String framework, String name, String path, List<String> tags, String state,
            String firstRevisionId, Instant createdAt) {
    }

    /** One revision of a plan; {@code head} tells whether it is the head of its milestone. */
    public record RevisionRow(String id, long revNo, String parentId, String state, String heldReason, int members,
            int added, int removed, int renamed, int disabled, String sourceRef, String createdBy, Instant createdAt,
            boolean head) {
    }

    /** One difference of a revision. */
    public record DiffRow(String caseId, String key, String change) {
    }

    /** One run in short. */
    public record RunRow(String id, long runNo, String revisionId, String runKey, String environment, String source,
            String state, int pass, int fail, int error, int skip, int flaky, String createdBy, Instant createdAt,
            Instant publishedAt) {
    }

    /** One result of a run. */
    public record ResultRow(String caseId, String key, String outcome, boolean flaky, int attempts, Long durationMs,
            String message) {
    }

    /** A case of the head that does not count yet, with where it stands. */
    public record GapRow(String caseId, String key, String standing) {
    }

    /**
     * The answer: the view, the project and milestone, the head and where the milestone stands (for the views of a milestone),
     * the revision or run asked for, and the rows of the view with the cursor of the next page.
     */
    public record View(String view, String projectId, String milestoneId, String headRevisionId, TestTally tally,
            RevisionRow revision, RunRow run, List<CaseRow> cases, List<DiffRow> diffs, List<RunRow> runs,
            List<ResultRow> results, List<GapRow> gaps, boolean truncated, String nextCursor) {
    }

    private record Filter(String project, String milestone, String view, String id, String contains, boolean unmetOnly) {
    }

    private final ProjectRepository projects;
    private final TestMilestones milestones;
    private final TestPlanRepository plans;
    private final TestRunRepository runs;
    private final TestStandings standings;
    private final Cursors cursors;

    public TestReadService(ProjectRepository projects, TestMilestones milestones, TestPlanRepository plans,
            TestRunRepository runs, TestStandings standings, Cursors cursors) {
        this.projects = projects;
        this.milestones = milestones;
        this.plans = plans;
        this.runs = runs;
        this.standings = standings;
        this.cursors = cursors;
    }

    public View read(Query q) {
        if (q.project() == null || q.project().isBlank()) {
            throw ValidationException.invalid("project_id", ValidationReason.REQUIRED);
        }
        String project = q.project().strip();
        if (!projects.existsById(ProjectId.of(project))) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project));
        }
        TestView view = q.view() == null ? defaultView(q) : Tokens.parse("view", q.view(), TestView.values());
        int limit = cursors.maxRows(q.maxRows()).value();
        String contains = view == TestView.CATALOG ? limitedContains(q.contains()) : null;
        boolean unmetOnly = view == TestView.RUN && Boolean.TRUE.equals(q.unmetOnly());
        String id = q.id() == null || q.id().isBlank() ? null : q.id().strip();
        return switch (view) {
            case CATALOG -> catalog(project, contains, limit, q.cursor());
            case REVISION -> revision(project, q, id);
            case DIFF -> diff(project, q, id, limit);
            case RUNS -> runList(project, q, limit);
            case RUN -> run(project, id, unmetOnly, limit, q.cursor());
            case GAPS -> gaps(project, q, limit);
        };
    }

    private View catalog(String project, String contains, int limit, String cursor) {
        Filter filter = new Filter(project, null, "catalog", null, contains, false);
        long after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::number).orElse(0L);
        List<TestPlanRepository.Case> rows = plans.casePage(project, contains, after, limit + 1);
        Page<CaseRow> page = page(rows, limit, filter, TestReadService::caseRow, c -> Long.toString(c.caseNo()));
        return new View("catalog", project, null, null, null, null, null, page.items(), null, null, null, null,
                page.truncated(), page.nextCursor());
    }

    private View revision(String project, Query q, String id) {
        TestPlanRepository.Revision revision;
        if (id != null) {
            revision = revisionOf(project, id);
        } else {
            TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
            Optional<String> headRev = headRevision(project, milestone.id());
            if (headRev.isEmpty()) {
                return new View("revision", project, milestone.id(), null, TestTally.EMPTY, null, null, null, null, null,
                        null, null, false, null);
            }
            revision = plans.revision(headRev.orElseThrow()).orElseThrow();
        }
        String headRev = headRevisionOrNull(project, revision.milestoneId());
        return new View("revision", project, revision.milestoneId(), headRev,
                TestTally.of(standings.of(project, revision.milestoneId()).values()), revisionRow(revision, headRev), null,
                null, null, null, null, null, false, null);
    }

    private View diff(String project, Query q, String id, int limit) {
        TestPlanRepository.Revision revision;
        if (id != null) {
            revision = revisionOf(project, id);
        } else {
            TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
            Optional<String> headRev = headRevision(project, milestone.id());
            if (headRev.isEmpty()) {
                return new View("diff", project, milestone.id(), null, null, null, null, null, List.of(), null, null, null,
                        false, null);
            }
            revision = plans.revision(headRev.orElseThrow()).orElseThrow();
        }
        Filter filter = new Filter(project, revision.milestoneId(), "diff", revision.id(), null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestPlanRepository.Diff> rows = plans.diffs(revision.id(), after, limit + 1);
        Map<String, TestPlanRepository.Case> cases = plans.cases(rows.stream().map(TestPlanRepository.Diff::caseId).toList());
        Page<DiffRow> page = page(rows, limit, filter,
                d -> new DiffRow(d.caseId(), keyOf(cases, d.caseId()), d.change().name()), TestPlanRepository.Diff::caseId);
        String headRev = headRevisionOrNull(project, revision.milestoneId());
        return new View("diff", project, revision.milestoneId(), headRev, null, revisionRow(revision, headRev), null, null,
                page.items(), null, null, null, page.truncated(), page.nextCursor());
    }

    private View runList(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Filter filter = new Filter(project, milestone.id(), "runs", null, null, false);
        long before = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<TestRunRepository.Run> rows = runs.runPage(project, milestone.id(), before, limit + 1);
        Page<RunRow> page = page(rows, limit, filter, TestReadService::runRow, r -> Long.toString(r.runNo()));
        String headRev = headRevisionOrNull(project, milestone.id());
        return new View("runs", project, milestone.id(), headRev, null, null, null, null, null, page.items(), null, null,
                page.truncated(), page.nextCursor());
    }

    private View run(String project, String id, boolean unmetOnly, int limit, String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String runId = TestRunId.of(id).value();
        TestRunRepository.Run run = runs.run(runId).filter(r -> Objects.equals(r.projectId(), project))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_run", runId)));
        Filter filter = new Filter(project, run.milestoneId(), "run", runId, null, unmetOnly);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestRunRepository.Result> rows = runs.resultPage(runId, after, unmetOnly, limit + 1);
        Map<String, TestPlanRepository.Case> cases = plans.cases(rows.stream().map(TestRunRepository.Result::caseId).toList());
        Page<ResultRow> page = page(rows, limit, filter, r -> new ResultRow(r.caseId(), keyOf(cases, r.caseId()),
                r.outcome().name(), r.flaky(), r.attempts(), r.durationMs(), r.message()), TestRunRepository.Result::caseId);
        String headRev = headRevisionOrNull(project, run.milestoneId());
        return new View("run", project, run.milestoneId(), headRev, null, null, runRow(run), null, null, null, page.items(),
                null, page.truncated(), page.nextCursor());
    }

    private View gaps(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Map<String, TestStanding> all = standings.of(project, milestone.id());
        String headRev = headRevisionOrNull(project, milestone.id());
        Filter filter = new Filter(project, milestone.id(), "gaps", headRev, null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<Map.Entry<String, TestStanding>> unmet = all.entrySet().stream().filter(e -> !e.getValue().satisfied())
                .filter(e -> e.getKey().compareTo(after) > 0).sorted(Map.Entry.comparingByKey())
                .limit(limit + 1L).toList();
        Map<String, TestPlanRepository.Case> cases = plans.cases(unmet.stream().map(Map.Entry::getKey).toList());
        Page<GapRow> page = page(unmet, limit, filter,
                e -> new GapRow(e.getKey(), keyOf(cases, e.getKey()), e.getValue().name()), Map.Entry::getKey);
        return new View("gaps", project, milestone.id(), headRev, TestTally.of(all.values()),
                null, null, null, null, null, null, page.items(), page.truncated(), page.nextCursor());
    }

    private TestPlanRepository.Revision revisionOf(String project, String id) {
        String revId = TestPlanRevId.of(id).value();
        return plans.revision(revId).filter(r -> Objects.equals(r.projectId(), project))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_plan", revId)));
    }

    /** A page of at most {@code limit} rows from {@code rows} (read one row more), with the cursor of the next page. */
    private <T, R> Page<R> page(List<T> rows, int limit, Filter filter, Function<T, R> view, Function<T, String> id) {
        boolean truncated = rows.size() > limit;
        return cursors.page(new KeysetPage<>(truncated ? rows.subList(0, limit) : rows, truncated), PageCursor.Kind.TESTS,
                filter, view, t -> null, id);
    }

    private static String limitedContains(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        if (value.length() > MAX_CONTAINS) {
            throw ValidationException.invalid("contains", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_CONTAINS));
        }
        return value;
    }

    private static String keyOf(Map<String, TestPlanRepository.Case> cases, String id) {
        TestPlanRepository.Case found = cases.get(id);
        return found == null ? null : found.caseKey();
    }

    private static CaseRow caseRow(TestPlanRepository.Case c) {
        List<String> tags = c.tags() == null ? List.of() : new ArrayList<>(Arrays.asList(c.tags().split(",")));
        return new CaseRow(c.id(), c.caseKey(), c.framework(), c.displayName(), c.sourcePath(), List.copyOf(tags), c.state(),
                c.firstRevId(), c.createdAt());
    }

    private static RevisionRow revisionRow(TestPlanRepository.Revision r, String headRev) {
        return new RevisionRow(r.id(), r.revNo(), r.parentRevId(), r.state().name(), r.heldReason(), r.members(), r.added(),
                r.removed(), r.renamed(), r.disabled(), r.sourceRef(), r.createdBy(), r.createdAt(),
                Objects.equals(r.id(), headRev));
    }

    private static RunRow runRow(TestRunRepository.Run r) {
        return new RunRow(r.id(), r.runNo(), r.planRevId(), r.runKey(), r.environment(), r.source().name(), r.state().name(),
                r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt());
    }

    /** The head revision of a milestone, empty when the milestone has no published plan yet. */
    private Optional<String> headRevision(String project, String milestoneId) {
        return plans.head(project, milestoneId).map(TestPlanRepository.Head::headRevId);
    }

    /** The head revision of a milestone for an answer, which leaves the field out when there is none. */
    private String headRevisionOrNull(String project, String milestoneId) {
        Optional<String> head = headRevision(project, milestoneId);
        return head.isPresent() ? head.orElseThrow() : null;
    }


    /** The revision of a milestone or of an id when one is named, the catalog of the project otherwise. */
    private static TestView defaultView(Query q) {
        boolean named = !isBlank(q.milestoneId()) || !isBlank(q.milestone()) || !isBlank(q.id());
        return named ? TestView.REVISION : TestView.CATALOG;
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

}
