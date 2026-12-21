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
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestView;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;

/**
 * Reads project-owned test cases, runs, gaps, scopes, and waivers for {@code ledger_tests}. Supported views:
 * {@code catalog}, {@code case}, {@code runs}, {@code run}, {@code gaps}, {@code scope}, and {@code waivers}.
 */
@Service
@Transactional(readOnly = true)
public class TestReadService {

    private static final int MAX_CONTAINS = 200;

    /** Query parameters for {@code ledger_tests}. */
    public record Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
            @Nullable String view, @Nullable String id, @Nullable String kind, @Nullable String state,
            @Nullable String priority, @Nullable String contains, @Nullable Boolean unmetOnly,
            @Nullable Integer maxRows, @Nullable String cursor) {

        /** Convenience constructor without kind/state/priority filters. */
        public Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
                @Nullable String view, @Nullable String id, @Nullable String contains, @Nullable Boolean unmetOnly,
                @Nullable Integer maxRows, @Nullable String cursor) {
            this(project, milestoneId, milestone, view, id, null, null, null, contains, unmetOnly, maxRows, cursor);
        }
    }

    /** One project-owned test case with full QA specification and linked milestone ids. */
    public record CaseRow(String id, String kind, String title, String purpose, @Nullable String preconditions,
            @Nullable String steps, @Nullable String expectedResult, @Nullable String priority,
            @Nullable String testRef, @Nullable String framework, @Nullable String sourcePath,
            List<String> tags, @Nullable String priorId, String state, long version, List<String> milestoneIds,
            String createdBy, Instant createdAt, String updatedBy, Instant updatedAt) {
    }

    /** One test run in short. */
    public record RunRow(String id, long runNo, String runKey, @Nullable String environment, String source,
            String state, int pass, int fail, int error, int skip, int flaky, String createdBy, Instant createdAt,
            @Nullable Instant publishedAt) {
    }

    /** One result of a run. */
    public record ResultRow(String caseId, @Nullable String kind, @Nullable String title, @Nullable String testRef,
            String outcome, boolean flaky, int attempts, @Nullable Long durationMs, @Nullable String message) {
    }

    /** A case of a milestone or scope with where it stands and any standing waiver. */
    public record GapRow(String caseId, @Nullable String kind, @Nullable String title, @Nullable String testRef,
            String standing, @Nullable String waiverId, @Nullable String waiverState) {
    }

    /** One selector of a test scope. */
    public record SelectorRow(int selectorNo, String mode, String kind, String pattern, String createdBy,
            Instant createdAt) {
    }

    /** The owner of a test scope: an issue or a task, the milestone it targets, and its selectors. */
    public record ScopeRow(String entity, String id, @Nullable String milestoneId, List<SelectorRow> selectors) {
    }

    /** One waiver of a case; {@code version} is the version to pass to a decision or a withdrawal. */
    public record WaiverRow(String id, String caseId, @Nullable String title, @Nullable String testRef, String kind,
            String state, String reason, String requestedBy, Instant requestedAt, @Nullable String decidedBy,
            @Nullable Instant decidedAt, @Nullable String decideReason, long version) {
    }

    /** Structured response for all {@code ledger_tests} views. */
    public record View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
            @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
            @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
            boolean truncated, @Nullable String nextCursor, @Nullable ScopeRow scope,
            @Nullable List<WaiverRow> waivers) {
    }

    private record Filter(String project, @Nullable String milestone, String view, @Nullable String id,
            @Nullable String kind, @Nullable String state, @Nullable String priority, @Nullable String contains,
            boolean unmetOnly) {
    }

    private final ProjectRepository projects;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestStandings standings;
    private final TestScopeRepository scopes;
    private final TestWaiverRepository waivers;
    private final EntityLookupRepository lookup;
    private final Cursors cursors;

    public TestReadService(ProjectRepository projects, TestMilestones milestones, TestCaseRepository caseRepo,
            TestRunRepository runs, TestStandings standings, TestScopeRepository scopes, TestWaiverRepository waivers,
            EntityLookupRepository lookup, Cursors cursors) {
        this.projects = projects;
        this.milestones = milestones;
        this.caseRepo = caseRepo;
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
            case CATALOG -> catalog(project, q, contains, limit);
            case CASE -> singleCase(project, id);
            case RUNS -> runList(project, q, limit);
            case RUN -> run(project, id, unmetOnly, limit, q.cursor());
            case GAPS -> gaps(project, q, limit);
            case SCOPE -> scope(project, id, limit, q.cursor());
            case WAIVERS -> waiverList(project, q, limit);
        };
    }

    private View catalog(String project, Query q, @Nullable String contains, int limit) {
        String milestoneId = null;
        if (!isBlank(q.milestoneId()) || !isBlank(q.milestone())) {
            milestoneId = milestones.milestone(project, q.milestoneId(), q.milestone()).id();
        }
        String kind = isBlank(q.kind()) ? null : TestCaseText.requiredKindCode(q.kind(), "kind");
        TestCaseState state = isBlank(q.state()) ? null : TestCaseState.parse("state", q.state());
        TestCasePriority priority = TestCaseText.optionalPriority(q.priority(), "priority");
        Filter filter = new Filter(project, milestoneId, "catalog", null, kind,
                state == null ? null : state.token(), priority == null ? null : priority.token(), contains, false);
        long after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number).orElse(0L);
        List<TestCaseRepository.Case> rows = caseRepo.casePage(project, milestoneId, kind, state, priority, null,
                contains, after, limit + 1);
        List<TestCaseRepository.Case> slice = rows.size() > limit ? rows.subList(0, limit) : rows;
        Map<String, List<TestCaseRepository.CaseMilestone>> msByCase = slice.isEmpty() ? Map.of()
                : caseRepo.milestonesByCases(project, slice.stream().map(TestCaseRepository.Case::id).toList());
        Page<CaseRow> page = page(rows, limit, filter,
                c -> caseRow(c, msByCase.getOrDefault(c.id(), List.of())), c -> Long.toString(c.caseNo()));
        TestTally tally = milestoneId == null ? null : TestTally.of(standings.of(project, milestoneId).values());
        return new View("catalog", project, milestoneId, tally, null, null, page.items(), null, null, null,
                page.truncated(), page.nextCursor(), null, null);
    }

    private View singleCase(String project, @Nullable String id) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        TestCaseRepository.Case found;
        if (TestCaseId.isPreV17Format(id)) {
            found = caseRepo.findByPriorId(id).filter(c -> Objects.equals(c.projectId(), project))
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", id)));
        } else {
            String canonical = TestCaseId.of(id).value();
            found = caseRepo.findCase(project, canonical)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", canonical)));
        }
        List<TestCaseRepository.CaseMilestone> linked = caseRepo.caseMilestones(project, found.id());
        return new View("case", project, null, null, caseRow(found, linked), null, null, null, null, null,
                false, null, null, null);
    }

    private View runList(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Filter filter = new Filter(project, milestone.id(), "runs", null, null, null, null, null, false);
        long before = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<TestRunRepository.Run> rows = runs.runPage(project, milestone.id(), before, limit + 1);
        Page<RunRow> page = page(rows, limit, filter, TestReadService::runRow, r -> Long.toString(r.runNo()));
        return new View("runs", project, milestone.id(), null, null, null, null, page.items(), null, null,
                page.truncated(), page.nextCursor(), null, null);
    }

    private View run(String project, @Nullable String id, boolean unmetOnly, int limit, @Nullable String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String runId = TestRunId.of(id).value();
        TestRunRepository.Run run = runs.run(runId).filter(r -> Objects.equals(r.projectId(), project))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_run", runId)));
        Filter filter = new Filter(project, run.milestoneId(), "run", runId, null, null, null, null, unmetOnly);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestRunRepository.Result> rows = runs.resultPage(runId, after, unmetOnly, limit + 1);
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(
                rows.stream().map(TestRunRepository.Result::caseId).toList());
        Page<ResultRow> page = page(rows, limit, filter, r -> {
            TestCaseRepository.Case c = cases.get(r.caseId());
            return new ResultRow(r.caseId(), c == null ? null : c.kindCode(), c == null ? null : c.title(),
                    c == null ? null : c.testRef(), r.outcome().name(), r.flaky(), r.attempts(), r.durationMs(),
                    r.message());
        }, TestRunRepository.Result::caseId);
        return new View("run", project, run.milestoneId(), null, null, runRow(run), null, null, page.items(),
                null, page.truncated(), page.nextCursor(), null, null);
    }

    private View gaps(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Map<String, TestStanding> all = standings.of(project, milestone.id());
        Filter filter = new Filter(project, milestone.id(), "gaps", null, null, null, null, null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<Map.Entry<String, TestStanding>> unmet = all.entrySet().stream().filter(e -> !e.getValue().satisfied())
                .filter(e -> e.getKey().compareTo(after) > 0).sorted(Map.Entry.comparingByKey())
                .limit(limit + 1L).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(unmet.stream().map(Map.Entry::getKey).toList());
        Map<String, TestWaiverRepository.Waiver> open = openWaivers(project, milestone.id());
        Page<GapRow> page = page(unmet, limit, filter, e -> gapRow(e, cases, open), Map.Entry::getKey);
        return new View("gaps", project, milestone.id(), TestTally.of(all.values()), null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), null, null);
    }

    private View scope(String project, @Nullable String id, int limit, @Nullable String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        EntityLookupRepository.TypedFound owner = lookup.findAny(List.of(id)).stream()
                .filter(f -> f.entity() == HistoryEntity.ISSUE || f.entity() == HistoryEntity.TASK)
                .filter(f -> Objects.equals(f.row().projectId(), project)).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_scope", id)));
        TestScopeRepository.Owner key = new TestScopeRepository.Owner(owner.entity().name(), owner.row().id());
        List<TestScopeRepository.Selector> selectors = scopes.selectors(key);
        String milestoneId = selectors.isEmpty() ? null : selectors.getFirst().milestoneId();
        ScopeRow row = new ScopeRow(owner.entity().token(), owner.row().id(), milestoneId, selectors.stream()
                .map(s -> new SelectorRow(s.selectorNo(), s.mode().name(), s.kind().name(), s.pattern(), s.createdBy(),
                        s.createdAt()))
                .toList());
        if (milestoneId == null) {
            return new View("scope", project, null, TestTally.EMPTY, null, null, null, null, null, List.of(),
                    false, null, row, null);
        }
        Map<String, TestStanding> all = standings.of(project, milestoneId);
        Set<String> members = scopes.members(key);
        Filter filter = new Filter(project, milestoneId, "scope", key.id(), null, null, null, null, false);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<Map.Entry<String, TestStanding>> inScope = all.entrySet().stream().filter(e -> members.contains(e.getKey()))
                .sorted(Map.Entry.comparingByKey()).toList();
        List<Map.Entry<String, TestStanding>> rows = inScope.stream().filter(e -> e.getKey().compareTo(after) > 0)
                .limit(limit + 1L).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(rows.stream().map(Map.Entry::getKey).toList());
        Map<String, TestWaiverRepository.Waiver> open = openWaivers(project, milestoneId);
        Page<GapRow> page = page(rows, limit, filter, e -> gapRow(e, cases, open), Map.Entry::getKey);
        return new View("scope", project, milestoneId,
                TestTally.of(inScope.stream().map(Map.Entry::getValue).toList()), null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), row, null);
    }

    private View waiverList(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Filter filter = new Filter(project, milestone.id(), "waivers", null, null, null, null, null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestWaiverRepository.Waiver> rows = waivers.ofMilestone(project, milestone.id(),
                List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED)).stream()
                .filter(w -> w.id().compareTo(after) > 0).sorted(Comparator.comparing(
                        TestWaiverRepository.Waiver::id)).limit(limit + 1L).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(
                rows.stream().map(TestWaiverRepository.Waiver::caseId).toList());
        Page<WaiverRow> page = page(rows, limit, filter, w -> {
            TestCaseRepository.Case c = cases.get(w.caseId());
            return new WaiverRow(w.id(), w.caseId(), c == null ? null : c.title(), c == null ? null : c.testRef(),
                    w.kind().name(), w.state().name(), w.reason(), w.requestedBy(), w.requestedAt(),
                    w.decidedBy(), w.decidedAt(), w.decideReason(), w.version());
        }, TestWaiverRepository.Waiver::id);
        return new View("waivers", project, milestone.id(), null, null, null, null, null, null, null,
                page.truncated(), page.nextCursor(), null, page.items());
    }

    private Map<String, TestWaiverRepository.Waiver> openWaivers(String project, String milestoneId) {
        Map<String, TestWaiverRepository.Waiver> out = new HashMap<>();
        waivers.ofMilestone(project, milestoneId, List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED))
                .forEach(w -> out.put(w.caseId(), w));
        return out;
    }

    private static GapRow gapRow(Map.Entry<String, TestStanding> e, Map<String, TestCaseRepository.Case> cases,
            Map<String, TestWaiverRepository.Waiver> open) {
        TestCaseRepository.Case c = cases.get(e.getKey());
        TestWaiverRepository.Waiver w = open.get(e.getKey());
        return new GapRow(e.getKey(), c == null ? null : c.kindCode(), c == null ? null : c.title(),
                c == null ? null : c.testRef(), e.getValue().name(), w == null ? null : w.id(),
                w == null ? null : w.state().name());
    }

    private <T, R> Page<R> page(List<T> rows, int limit, Filter filter, Function<T, R> view, Function<T, String> id) {
        boolean truncated = rows.size() > limit;
        return cursors.page(new KeysetPage<>(truncated ? rows.subList(0, limit) : rows, truncated), PageCursor.Kind.TESTS,
                filter, view, _ -> null, id);
    }

    private static @Nullable String limitedContains(@Nullable String raw) {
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

    private static CaseRow caseRow(TestCaseRepository.Case c, List<TestCaseRepository.CaseMilestone> linked) {
        List<String> tags = c.tags() == null || c.tags().isEmpty() ? List.of()
                : List.copyOf(new ArrayList<>(Arrays.asList(c.tags().split(","))));
        List<String> msIds = linked.stream().map(TestCaseRepository.CaseMilestone::milestoneId).toList();
        return new CaseRow(c.id(), c.kindCode(), c.title(), c.purpose(), c.preconditions(), c.steps(),
                c.expectedResult(), c.priority() == null ? null : c.priority().token(), c.testRef(), c.framework(),
                c.sourcePath(), tags, c.priorId(), c.state().token(), c.version(), msIds, c.createdBy(), c.createdAt(),
                c.updatedBy(), c.updatedAt());
    }

    private static RunRow runRow(TestRunRepository.Run r) {
        return new RunRow(r.id(), r.runNo(), r.runKey(), r.environment(), r.source().name(), r.state().name(),
                r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt());
    }

    private static TestView defaultView(Query q) {
        if (!isBlank(q.id())) {
            try {
                TestRunId.of(q.id().strip());
                return TestView.RUN;
            } catch (ValidationException notRunId) {
                return TestView.CASE;
            }
        }
        return TestView.CATALOG;
    }

    private static boolean isBlank(@Nullable String text) {
        return text == null || text.isBlank();
    }
}
