// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestView;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestPlanRevId;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;

/**
 * Reads the test cases of a project for {@code ledger_tests}: the catalog, a revision of the plan of a milestone with where the
 * milestone stands, the differences of a revision, the runs of a milestone, one run with its results, the cases of the head
 * that do not count yet, the test scope of an issue or a task, and the waivers of a milestone. Lists are paged by a cursor in a
 * fixed order.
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

    /**
     * A case of the head with where it stands: in the gaps, one that does not count yet; in a scope, every case of it. A waiver
     * asked for or approved for the case is named with its state.
     */
    public record GapRow(String caseId, String key, String standing, String waiverId, String waiverState) {
    }

    /** One selector of a test scope. */
    public record SelectorRow(int selectorNo, String mode, String kind, String pattern, String createdBy,
            Instant createdAt) {
    }

    /** The owner of a test scope: an issue or a task, the milestone whose plan it reads, and its selectors. */
    public record ScopeRow(String entity, String id, String milestoneId, List<SelectorRow> selectors) {
    }

    /** One waiver of a case; {@code version} is the version to pass to a decision or a withdrawal. */
    public record WaiverRow(String id, String caseId, String key, String kind, String state, String reason,
            String planRevisionId, String requestedBy, Instant requestedAt, String decidedBy, Instant decidedAt,
            String decideReason, long version) {
    }

    /**
     * The answer: the view, the project and milestone, the head and where the milestone stands (for the views of a milestone),
     * the revision or run asked for, and the rows of the view with the cursor of the next page.
     */
    public record View(String view, String projectId, String milestoneId, String headRevisionId, TestTally tally,
            RevisionRow revision, RunRow run, List<CaseRow> cases, List<DiffRow> diffs, List<RunRow> runs,
            List<ResultRow> results, List<GapRow> gaps, boolean truncated, String nextCursor, ScopeRow scope,
            List<WaiverRow> waivers) {

        View(String view, String projectId, String milestoneId, String headRevisionId, TestTally tally, RevisionRow revision,
                RunRow run, List<CaseRow> cases, List<DiffRow> diffs, List<RunRow> runs, List<ResultRow> results,
                List<GapRow> gaps, boolean truncated, String nextCursor) {
            this(view, projectId, milestoneId, headRevisionId, tally, revision, run, cases, diffs, runs, results, gaps,
                    truncated, nextCursor, null, null);
        }
    }

    private record Filter(String project, String milestone, String view, String id, String contains, boolean unmetOnly) {
    }

    private final ProjectRepository projects;
    private final TestMilestones milestones;
    private final TestPlanRepository plans;
    private final TestRunRepository runs;
    private final TestStandings standings;
    private final TestScopeRepository scopes;
    private final TestWaiverRepository waivers;
    private final EntityLookupRepository lookup;
    private final Cursors cursors;

    public TestReadService(ProjectRepository projects, TestMilestones milestones, TestPlanRepository plans,
            TestRunRepository runs, TestStandings standings, TestScopeRepository scopes, TestWaiverRepository waivers,
            EntityLookupRepository lookup, Cursors cursors) {
        this.projects = projects;
        this.milestones = milestones;
        this.plans = plans;
        this.runs = runs;
        this.standings = standings;
        this.scopes = scopes;
        this.waivers = waivers;
        this.lookup = lookup;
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
            case SCOPE -> scope(project, id, limit, q.cursor());
            case WAIVERS -> waiverList(project, q, limit);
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
        Map<String, TestWaiverRepository.Waiver> open = openWaivers(project, milestone.id());
        Page<GapRow> page = page(unmet, limit, filter, e -> gapRow(e, cases, open), Map.Entry::getKey);
        return new View("gaps", project, milestone.id(), headRev, TestTally.of(all.values()),
                null, null, null, null, null, null, page.items(), page.truncated(), page.nextCursor());
    }

    private View scope(String project, String id, int limit, String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        EntityLookupRepository.TypedFound owner = lookup.findAny(List.of(id)).stream()
                .filter(f -> f.entity() == HistoryEntity.ISSUE || f.entity() == HistoryEntity.TASK)
                .filter(f -> Objects.equals(f.row().projectId(), project)).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_scope", id)));
        TestScopeRepository.Owner key = new TestScopeRepository.Owner(owner.entity().name(), owner.row().id());
        List<TestScopeRepository.Selector> selectors = scopes.selectors(key);
        String milestoneId = selectors.isEmpty() ? null : selectors.get(0).milestoneId();
        ScopeRow row = new ScopeRow(owner.entity().token(), owner.row().id(), milestoneId, selectors.stream()
                .map(s -> new SelectorRow(s.selectorNo(), s.mode().name(), s.kind().name(), s.pattern(), s.createdBy(),
                        s.createdAt()))
                .toList());
        if (milestoneId == null) {
            return new View("scope", project, null, null, TestTally.EMPTY, null, null, null, null, null, null, List.of(),
                    false, null, row, null);
        }
        Map<String, TestStanding> all = standings.of(project, milestoneId);
        Set<String> members = scopes.members(key);
        String headRev = headRevisionOrNull(project, milestoneId);
        Filter filter = new Filter(project, milestoneId, "scope", key.id(), null, false);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<Map.Entry<String, TestStanding>> inScope = all.entrySet().stream().filter(e -> members.contains(e.getKey()))
                .sorted(Map.Entry.comparingByKey()).toList();
        List<Map.Entry<String, TestStanding>> rows = inScope.stream().filter(e -> e.getKey().compareTo(after) > 0)
                .limit(limit + 1L).toList();
        Map<String, TestPlanRepository.Case> cases = plans.cases(rows.stream().map(Map.Entry::getKey).toList());
        Map<String, TestWaiverRepository.Waiver> open = openWaivers(project, milestoneId);
        Page<GapRow> page = page(rows, limit, filter, e -> gapRow(e, cases, open), Map.Entry::getKey);
        return new View("scope", project, milestoneId, headRev,
                TestTally.of(inScope.stream().map(Map.Entry::getValue).toList()), null, null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), row, null);
    }

    private View waiverList(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        String headRev = headRevisionOrNull(project, milestone.id());
        Filter filter = new Filter(project, milestone.id(), "waivers", null, null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestWaiverRepository.Waiver> rows = waivers.ofMilestone(project, milestone.id(),
                List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED)).stream()
                .filter(w -> w.id().compareTo(after) > 0).sorted(Comparator.comparing(
                        TestWaiverRepository.Waiver::id)).limit(limit + 1L).toList();
        Map<String, TestPlanRepository.Case> cases = plans.cases(rows.stream().map(TestWaiverRepository.Waiver::caseId)
                .toList());
        Page<WaiverRow> page = page(rows, limit, filter, w -> new WaiverRow(w.id(), w.caseId(), keyOf(cases, w.caseId()),
                w.kind().name(), w.state().name(), w.reason(), w.planRevId(), w.requestedBy(), w.requestedAt(),
                w.decidedBy(), w.decidedAt(), w.decideReason(), w.version()), TestWaiverRepository.Waiver::id);
        return new View("waivers", project, milestone.id(), headRev, null, null, null, null, null, null, null, null,
                page.truncated(), page.nextCursor(), null, page.items());
    }

    /** The waivers of a milestone that are asked for or approved, by case. */
    private Map<String, TestWaiverRepository.Waiver> openWaivers(String project, String milestoneId) {
        Map<String, TestWaiverRepository.Waiver> out = new HashMap<>();
        waivers.ofMilestone(project, milestoneId, List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED))
                .forEach(w -> out.put(w.caseId(), w));
        return out;
    }

    private static GapRow gapRow(Map.Entry<String, TestStanding> e, Map<String, TestPlanRepository.Case> cases,
            Map<String, TestWaiverRepository.Waiver> open) {
        TestWaiverRepository.Waiver w = open.get(e.getKey());
        return new GapRow(e.getKey(), keyOf(cases, e.getKey()), e.getValue().name(), w == null ? null : w.id(),
                w == null ? null : w.state().name());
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
        return new CaseRow(c.id(), c.caseKey(), c.framework(), c.displayName(), c.sourcePath(), List.copyOf(tags),
                c.state().token(), c.firstRevId(), c.createdAt());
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
