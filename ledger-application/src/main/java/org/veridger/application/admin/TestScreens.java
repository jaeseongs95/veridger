// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.ConsoleTestCaseOperation;
import org.veridger.application.write.ConsoleTestCaseOperation.ManualCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestPlanRevId;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;

/**
 * Screen application service for the admin console's unified "Tests & Verifications" test tabs: catalog cases
 * ({@code /tests}, {@code /tests/{id}}, {@code /tests/new}), milestone plans and waivers ({@code /tests/plans},
 * {@code /tests/revisions/{id}}), and test runs ({@code /tests/runs}, {@code /tests/runs/{id}}). All lists use
 * database keyset paging and server-side filtering; no repository type is exposed in public signatures.
 */
@Service
@Transactional
public class TestScreens {

    private static final int MAX_QUERY_LEN = 200;
    private static final int DETAIL_LIST_LIMIT = 50;
    private static final int UNMET_PREVIEW_LIMIT = 10;
    private static final Set<String> CASE_STATES = Set.of("ACTIVE", "RETIRED");

    /** Request parameters for {@code GET /tests}. */
    public record CaseListRequest(String project, String q, String state, String framework, int limit, String cursor) {
    }

    /** Request parameters for {@code GET /tests/plans}. */
    public record PlanListRequest(String project, String milestoneId, String revState, String waiverState, int limit,
            String revCursor, String waiverCursor) {
    }

    /** Request parameters for {@code GET /tests/runs}. */
    public record RunListRequest(String project, String milestoneId, String state, String source, int limit,
            String cursor) {
    }

    /** Request parameters for {@code GET /tests/runs/{id}}. */
    public record RunDetailRequest(String id, boolean unmetOnly, String outcome, String q, int limit, String cursor) {
    }

    /** Submitted form values for {@code POST /tests}. */
    public record NewCaseForm(String project, String caseKey, String framework, String displayName, String sourcePath,
            String tags, String milestoneId) {
    }

    /** Submitted form values for {@code POST /tests/revisions/{id}/decision}. */
    public record PlanDecisionForm(String revId, String decision, Long expectedVersion, String reason,
            String operationKey) {
    }

    /** Submitted form values for {@code POST /tests/waivers/{id}/decision}. */
    public record WaiverDecisionForm(String waiverId, String decision, Long expectedVersion, String reason,
            String operationKey, String returnProject, String returnMilestoneId) {
    }

    /** Outcome returned after deciding a held revision so the controller redirects to its canonical id. */
    public record PlanDecisionOutcome(String revId, String decision) {
    }

    /** Outcome returned after deciding a waiver so the controller redirects to the originating plans view. */
    public record WaiverDecisionOutcome(String projectId, String milestoneId, String decision) {
    }

    /** One catalog case row. */
    public record CaseItemView(String id, long caseNo, String key, String framework, String displayName,
            String sourcePath, List<String> tags, String firstRevId, boolean manualOrigin, String state,
            String createdBy, Instant createdAt) {
    }

    /** One rename alias row on a case detail page. */
    public record CaseAliasView(String oldCaseId, String newCaseId, String revId, boolean incoming) {
    }

    /** One milestone plan currently holding a case. */
    public record CaseMilestoneView(String milestoneId, String milestoneName, String revId, boolean disabled) {
    }

    /** One issue or task whose scope includes a case. */
    public record CaseScopeOwnerView(String entity, String id) {
    }

    /** One published result row on a case detail page. */
    public record CaseResultView(String runId, long runNo, String milestoneId, String milestoneName, String planRevId,
            String outcome, boolean flaky, int attempts, Long durationMs, String message, Instant runAt) {
    }

    /** Reviewer decision attached to a held revision. */
    public record DecisionView(String decision, String reason, String decidedBy, Instant decidedAt) {
    }

    /** One plan revision row (effective state reflects reviewer decision on HELD revisions). */
    public record RevisionItemView(String id, long revNo, String milestoneId, String milestoneName, String parentRevId,
            String sourceRef, int members, int added, int removed, int renamed, int disabled, String rawState,
            String effectiveState, String heldReason, String createdBy, Instant createdAt, boolean head,
            DecisionView decision, boolean awaitingDecision, long headVersion, boolean publishable) {
    }

    /** One diff row on a revision detail page. */
    public record DiffItemView(String caseId, String key, String displayName, String change) {
    }

    /** One case waiver row. */
    public record WaiverItemView(String id, String projectId, String milestoneId, String milestoneName, String caseId,
            String caseKey, String planRevId, String kind, String state, String reason, String requestedBy,
            Instant requestedAt, String decidedBy, Instant decidedAt, String decideReason, long version,
            boolean awaitingDecision, String operationKey) {
    }

    /** One unmet case shown in the milestone plan summary. */
    public record UnmetCaseView(String caseId, String key, String displayName, String standing) {
    }

    /** Current head plan summary for a milestone selected on {@code /tests/plans}. */
    public record PlanSummaryView(String milestoneId, String milestoneName, boolean hasPlan, String headRevId,
            int members, int met, int failed, int notRun, int waived, int unmet, int heldCount,
            List<UnmetCaseView> unmetPreview, boolean hasMoreUnmet) {
    }

    /** Upload/parse failure details attached to a {@code FAILED_IMPORT} test run. */
    public record IngestErrorView(String ingestId, String format, String state, Long errorLine, String errorText) {
    }

    /** One test run row. */
    public record RunItemView(String id, long runNo, String milestoneId, String milestoneName, String planRevId,
            String runKey, String environment, String source, String ciSubject, String ciRef, String ciCommit,
            int expectedShards, String state, int pass, int fail, int error, int skip, int flaky, String createdBy,
            Instant createdAt, Instant publishedAt, IngestErrorView ingestError, boolean ciGateExcluded) {
    }

    /** One recorded shard on a run detail page. */
    public record ShardView(int shardNo, String payloadSha256, int rowCount) {
    }

    /** One test result row on a run detail page. */
    public record RunResultView(String caseId, String key, String displayName, int shardNo, String outcome,
            boolean flaky, int attempts, Long durationMs, String message) {
    }

    /** Screen result wrapper for a list view whose paging links are built by {@code TestPages}. */
    public record ListView<T>(ProjectChoice choice, boolean testsEnabled, Map<String, Object> data, Page<T> page,
            List<LedgerSession> sessions) {
    }

    /** Screen result wrapper for {@code /tests/plans}, which carries two independently paged lists. */
    public record PlansView(ProjectChoice choice, boolean testsEnabled, Map<String, Object> data,
            Page<RevisionItemView> revisions, Page<WaiverItemView> waivers, List<LedgerSession> sessions) {
    }

    private record CasesFilterKey(String kind, String project, String q, String state, String framework) {
    }

    private record CaseResultsFilterKey(String kind, String caseId) {
    }

    private record RevisionsFilterKey(String kind, String project, String milestoneId, String state) {
    }

    private record WaiversFilterKey(String kind, String project, String milestoneId, String state) {
    }

    private record DiffsFilterKey(String kind, String revId) {
    }

    private record RunsFilterKey(String kind, String project, String milestoneId, String state, String source) {
    }

    private record RunResultsFilterKey(String kind, String runId, boolean unmetOnly, String outcome, String q) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final MilestoneRepository milestoneRepo;
    private final ProjectAttributeService attributes;
    private final TestPlanRepository plans;
    private final TestRunRepository runs;
    private final TestScopeRepository scopes;
    private final TestWaiverRepository waivers;
    private final TestIngestRepository ingests;
    private final TestStandings standings;
    private final Cursors cursors;
    private final PageSessions pageSessions;
    private final ConsoleTestService consoleTests;

    public TestScreens(ChoiceLists choices, MilestoneService milestones, MilestoneRepository milestoneRepo,
            ProjectAttributeService attributes, TestPlanRepository plans, TestRunRepository runs,
            TestScopeRepository scopes, TestWaiverRepository waivers, TestIngestRepository ingests,
            TestStandings standings, Cursors cursors, PageSessions pageSessions, ConsoleTestService consoleTests) {
        this.choices = choices;
        this.milestones = milestones;
        this.milestoneRepo = milestoneRepo;
        this.attributes = attributes;
        this.plans = plans;
        this.runs = runs;
        this.scopes = scopes;
        this.waivers = waivers;
        this.ingests = ingests;
        this.standings = standings;
        this.cursors = cursors;
        this.pageSessions = pageSessions;
        this.consoleTests = consoleTests;
    }

    /** Catalog list ({@code GET /tests}). */
    @Transactional(readOnly = true)
    public ListView<CaseItemView> cases(CaseListRequest req) {
        ProjectChoice choice = selectProject(req.project());
        boolean enabled = isTestsEnabled(choice);
        Map<String, Object> data = new LinkedHashMap<>();
        putNav(data, choice, enabled);
        if (!enabled || choice.selected() == null) {
            return new ListView<>(choice, false, data, new Page<>(List.of(), false, null), List.of());
        }
        String project = choice.selected();
        String q = cleanQuery("q", req.q());
        String state = parseCaseState(req.state());
        String framework = cleanOptional(req.framework(), 32);
        CasesFilterKey key = new CasesFilterKey("cases", project, q, state, framework);
        long afterNo = cursors.decode(req.cursor(), PageCursor.Kind.TESTS, key).map(Cursors.Position::number)
                .orElse(0L);
        List<TestPlanRepository.Case> found = plans.casePage(project, q, state, framework, afterNo, req.limit() + 1);
        boolean truncated = found.size() > req.limit();
        List<TestPlanRepository.Case> slice = truncated ? found.subList(0, req.limit()) : found;
        List<CaseItemView> items = slice.stream().map(TestScreens::caseView).toList();
        String next = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null,
                Long.toString(slice.getLast().caseNo())) : null;
        data.put("frameworks", plans.frameworks(project));
        data.put("caseStates", List.of("ACTIVE", "RETIRED"));
        return new ListView<>(choice, true, data, new Page<>(items, truncated, next),
                pageSessions.of(items.stream().map(CaseItemView::createdBy)));
    }

    /** Single test case detail ({@code GET /tests/{id}}) with keyset-paged published results. */
    @Transactional(readOnly = true)
    public PageModel caseDetail(String id, int limit, String cursor) {
        String canonical = TestCaseId.of(id == null ? null : id.strip()).value();
        TestPlanRepository.Case found = plans.findCase(canonical)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", canonical)));
        CaseItemView caseView = caseView(found);
        String project = found.projectId();

        List<TestPlanRepository.CaseAlias> rawAliases = plans.aliasesByCase(project, canonical);
        List<CaseAliasView> aliasViews = rawAliases.stream()
                .map(a -> new CaseAliasView(a.oldCaseId(), a.newCaseId(), a.revId(),
                        Objects.equals(canonical, a.newCaseId())))
                .toList();
        List<TestPlanRepository.CaseMilestone> rawPlans = plans.caseMilestones(project, canonical);
        List<TestScopeRepository.Owner> rawOwners = scopes.ownersOfCase(project, canonical, DETAIL_LIST_LIMIT);
        List<TestWaiverRepository.Waiver> rawWaivers = waivers.ofCase(project, canonical, DETAIL_LIST_LIMIT);

        CaseResultsFilterKey key = new CaseResultsFilterKey("case_results", canonical);
        long beforeRunNo = cursors.decode(cursor, PageCursor.Kind.TESTS, key).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<Map.Entry<TestRunRepository.Run, TestRunRepository.Result>> rawResults = runs.caseResultsPage(project,
                canonical, beforeRunNo, limit + 1);
        boolean truncated = rawResults.size() > limit;
        List<Map.Entry<TestRunRepository.Run, TestRunRepository.Result>> resultSlice = truncated
                ? rawResults.subList(0, limit) : rawResults;
        String nextCursor = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null,
                Long.toString(resultSlice.getLast().getKey().runNo())) : null;

        Set<String> milestoneIds = new LinkedHashSet<>();
        rawPlans.forEach(p -> milestoneIds.add(p.milestoneId()));
        rawWaivers.forEach(w -> milestoneIds.add(w.milestoneId()));
        resultSlice.forEach(e -> milestoneIds.add(e.getKey().milestoneId()));
        Map<String, String> milestoneNames = milestoneIds.isEmpty() ? Map.of() : milestoneRepo.names(milestoneIds);

        List<CaseMilestoneView> planViews = rawPlans.stream()
                .map(p -> new CaseMilestoneView(p.milestoneId(),
                        milestoneNames.getOrDefault(p.milestoneId(), p.milestoneId()), p.revId(), p.disabled()))
                .toList();
        List<CaseScopeOwnerView> ownerViews = rawOwners.stream()
                .map(o -> new CaseScopeOwnerView(o.entity().toLowerCase(Locale.ROOT), o.id())).toList();
        List<WaiverItemView> waiverViews = rawWaivers.stream()
                .map(w -> waiverView(w, milestoneNames, canonical, found.caseKey(), null)).toList();
        List<CaseResultView> resultViews = resultSlice.stream().map(e -> {
            TestRunRepository.Run r = e.getKey();
            TestRunRepository.Result res = e.getValue();
            return new CaseResultView(r.id(), r.runNo(), r.milestoneId(),
                    milestoneNames.getOrDefault(r.milestoneId(), r.milestoneId()), r.planRevId(), res.outcome().name(),
                    res.flaky(), res.attempts(), res.durationMs(), res.message(),
                    r.publishedAt() != null ? r.publishedAt() : r.createdAt());
        }).toList();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("testCase", caseView);
        model.put("projectName", choices.projectName(project));
        model.put("aliases", aliasViews);
        model.put("casePlans", planViews);
        model.put("scopeOwners", ownerViews);
        model.put("caseWaivers", waiverViews);
        model.put("resultsPage", new Page<>(resultViews, truncated, nextCursor));
        putNavForProject(model, project);

        Stream<String> authors = Stream.of(Stream.of(found.createdBy()),
                rawWaivers.stream().map(TestWaiverRepository.Waiver::requestedBy),
                rawWaivers.stream().map(TestWaiverRepository.Waiver::decidedBy)).flatMap(s -> s)
                .filter(Objects::nonNull);
        return new PageModel(model, pageSessions.of(authors));
    }

    /** Manual case registration form ({@code GET /tests/new}). */
    @Transactional(readOnly = true)
    public PageModel newCaseForm(String requestedProject) {
        return newCaseFormModel(requestedProject, null);
    }

    /** Registers a manual test case ({@code POST /tests}); on error re-renders the form with submitted values. */
    public String createCase(OwnerIdentity owner, NewCaseForm form, FailurePage<PageModel> failure) {
        failure.show(() -> newCaseFormModel(form.project(), form));
        return consoleTests.addManualCase(owner, new ManualCaseCommand(form.project(), form.caseKey(), form.framework(),
                form.displayName(), form.sourcePath(), form.tags(), form.milestoneId())).caseId();
    }

    private PageModel newCaseFormModel(String requestedProject, NewCaseForm submitted) {
        ProjectChoice choice = selectProject(requestedProject);
        boolean enabled = isTestsEnabled(choice);
        List<ProjectView> enabledProjects = choice.projects().stream().filter(ProjectView::testsEnabled).toList();
        List<MilestoneService.Milestone> activeMilestones = enabled && choice.selected() != null
                ? milestones.list(choice.selected(), false).reversed() : List.of();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        model.put("enabledProjects", enabledProjects);
        model.put("testsEnabled", enabled);
        model.put("activeMilestones", activeMilestones);
        model.put("caseForm", submitted != null ? submitted
                : new NewCaseForm(choice.selected(), "", "", "", "", "", ""));
        putNav(model, choice, enabled);
        return PageModel.of(model);
    }

    /** Milestone plans, revisions, and case waivers ({@code GET /tests/plans}). */
    @Transactional(readOnly = true)
    public PlansView plans(PlanListRequest req) {
        return plansView(req, null, null);
    }

    private PlansView plansView(PlanListRequest req, String failedWaiverId, WaiverDecisionForm failedWaiverForm) {
        ProjectChoice choice = selectProject(req.project());
        boolean enabled = isTestsEnabled(choice);
        Map<String, Object> data = new LinkedHashMap<>();
        putNav(data, choice, enabled);
        if (!enabled || choice.selected() == null) {
            Page<RevisionItemView> emptyRevs = new Page<>(List.of(), false, null);
            Page<WaiverItemView> emptyWaivers = new Page<>(List.of(), false, null);
            return new PlansView(choice, false, data, emptyRevs, emptyWaivers, List.of());
        }
        String project = choice.selected();
        List<MilestoneService.Milestone> projectMilestones = milestones.list(project, true).reversed();
        Map<String, String> milestoneNames = new LinkedHashMap<>();
        projectMilestones.forEach(m -> milestoneNames.put(m.id(), m.name()));
        String milestoneId = cleanOptional(req.milestoneId(), 200);
        if (milestoneId != null && !milestoneNames.containsKey(milestoneId)) {
            milestoneNames.put(milestoneId, milestoneId);
        }
        TestPlanState revState = parsePlanState(req.revState());
        TestWaiverState waiverState = parseWaiverState(req.waiverState());

        // Revisions keyset page
        RevisionsFilterKey revKey = new RevisionsFilterKey("revisions", project, milestoneId,
                revState == null ? null : revState.name());
        long beforeRevNo = cursors.decode(req.revCursor(), PageCursor.Kind.TESTS, revKey).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<TestPlanRepository.Revision> rawRevs = plans.revisionsPage(project, milestoneId, revState, beforeRevNo,
                req.limit() + 1);
        boolean revTruncated = rawRevs.size() > req.limit();
        List<TestPlanRepository.Revision> revSlice = revTruncated ? rawRevs.subList(0, req.limit()) : rawRevs;
        String nextRevCursor = revTruncated ? cursors.encode(PageCursor.Kind.TESTS, revKey, null,
                Long.toString(revSlice.getLast().revNo())) : null;

        Map<String, TestPlanRepository.Head> heads = plans.heads(project);
        Map<String, TestPlanRepository.Decision> decisions = revSlice.isEmpty() ? Map.of()
                : plans.decisions(revSlice.stream().map(TestPlanRepository.Revision::id).toList());
        List<RevisionItemView> revViews = revSlice.stream()
                .map(r -> revisionView(r, milestoneNames, heads.get(r.milestoneId()), decisions.get(r.id()))).toList();

        // Waivers keyset page
        WaiversFilterKey waiverKey = new WaiversFilterKey("waivers", project, milestoneId,
                waiverState == null ? null : waiverState.name());
        Optional<Cursors.Position> waiverPos = cursors.decode(req.waiverCursor(), PageCursor.Kind.TESTS, waiverKey);
        Instant beforeAt = waiverPos.isPresent() ? parseCursorInstant(waiverPos.orElseThrow().sortKey()) : null;
        String beforeWaiverId = waiverPos.isPresent() ? waiverPos.orElseThrow().id() : null;
        List<TestWaiverRepository.Waiver> rawWaivers = waivers.waiverPage(project, milestoneId, waiverState, beforeAt,
                beforeWaiverId, req.limit() + 1);
        boolean waiverTruncated = rawWaivers.size() > req.limit();
        List<TestWaiverRepository.Waiver> waiverSlice = waiverTruncated
                ? rawWaivers.subList(0, req.limit()) : rawWaivers;
        String nextWaiverCursor = waiverTruncated ? cursors.encode(PageCursor.Kind.TESTS, waiverKey,
                waiverSlice.getLast().requestedAt().toString(), waiverSlice.getLast().id()) : null;

        Map<String, TestPlanRepository.Case> waiverCases = waiverSlice.isEmpty() ? Map.of()
                : plans.cases(waiverSlice.stream().map(TestWaiverRepository.Waiver::caseId).distinct().toList());
        List<WaiverItemView> waiverViews = waiverSlice.stream().map(w -> {
            TestPlanRepository.Case c = waiverCases.get(w.caseId());
            String opKey = null;
            if (w.state() == TestWaiverState.REQUESTED) {
                opKey = Objects.equals(failedWaiverId, w.id()) && failedWaiverForm != null
                        && failedWaiverForm.operationKey() != null && !failedWaiverForm.operationKey().isBlank()
                        ? failedWaiverForm.operationKey() : UUID.randomUUID().toString();
            }
            return waiverView(w, milestoneNames, w.caseId(), c == null ? w.caseId() : c.caseKey(), opKey);
        }).toList();

        if (milestoneId != null) {
            data.put("planSummary", planSummary(project, milestoneId,
                    milestoneNames.getOrDefault(milestoneId, milestoneId), heads.get(milestoneId)));
        }
        data.put("milestones", projectMilestones);
        data.put("planStates", List.of(TestPlanState.PUBLISHED, TestPlanState.HELD, TestPlanState.ABANDONED));
        data.put("waiverStates", List.of(TestWaiverState.values()));
        if (failedWaiverId != null) {
            data.put("failedWaiverId", failedWaiverId);
            data.put("failedWaiverForm", failedWaiverForm);
        }

        Stream<String> authors = Stream.of(
                revSlice.stream().map(TestPlanRepository.Revision::createdBy),
                decisions.values().stream().map(TestPlanRepository.Decision::decidedBy),
                waiverSlice.stream().map(TestWaiverRepository.Waiver::requestedBy),
                waiverSlice.stream().map(TestWaiverRepository.Waiver::decidedBy))
                .flatMap(s -> s).filter(Objects::nonNull);
        return new PlansView(choice, true, data, new Page<>(revViews, revTruncated, nextRevCursor),
                new Page<>(waiverViews, waiverTruncated, nextWaiverCursor), pageSessions.of(authors));
    }

    /** Plan revision detail ({@code GET /tests/revisions/{id}}) with diffs and HELD decision form. */
    @Transactional(readOnly = true)
    public PageModel revision(String id, int limit, String cursor) {
        return revisionModel(id, limit, cursor, null);
    }

    /** Reviewer decision (publish/abandon) on a HELD plan revision ({@code POST /tests/revisions/{id}/decision}). */
    public PlanDecisionOutcome decidePlan(OwnerIdentity owner, PlanDecisionForm form, FailurePage<PageModel> failure) {
        failure.show(() -> revisionModel(form.revId(), 50, null, form));
        var result = consoleTests.decidePlan(owner, form.operationKey(), form.revId(), form.decision(),
                form.expectedVersion(), form.reason());
        return new PlanDecisionOutcome(result.id(), result.to());
    }

    /** Reviewer decision (approve/reject) on a REQUESTED case waiver ({@code POST /tests/waivers/{id}/decision}). */
    public WaiverDecisionOutcome decideWaiver(OwnerIdentity owner, WaiverDecisionForm form,
            FailurePage<PlansView> failure) {
        String resolvedProject = resolveWaiverProject(form);
        String resolvedMilestone = resolveReturnMilestone(resolvedProject, form.returnMilestoneId());
        failure.show(() -> plansView(
                new PlanListRequest(resolvedProject, resolvedMilestone, null, null, 50, null, null),
                form.waiverId(), form));
        String decidedTo = consoleTests.decideWaiver(owner, form.operationKey(), form.waiverId(), form.decision(),
                form.expectedVersion(), form.reason()).to();
        return new WaiverDecisionOutcome(resolvedProject, resolvedMilestone, decidedTo);
    }

    private String resolveWaiverProject(WaiverDecisionForm form) {
        if (form.waiverId() != null && !form.waiverId().isBlank()) {
            Optional<TestWaiverRepository.Waiver> found = waivers.find(form.waiverId().strip());
            if (found.isPresent()) {
                return found.orElseThrow().projectId();
            }
        }
        return selectProject(form.returnProject()).selected();
    }

    private String resolveReturnMilestone(String projectId, String requestedMilestoneId) {
        if (projectId == null || requestedMilestoneId == null || requestedMilestoneId.isBlank()) {
            return null;
        }
        String candidate = requestedMilestoneId.strip();
        return milestoneRepo.findById(projectId, candidate).isPresent() ? candidate : null;
    }

    private PageModel revisionModel(String id, int limit, String cursor, PlanDecisionForm refused) {
        String revId = TestPlanRevId.of(id == null ? null : id.strip()).value();
        TestPlanRepository.Revision rev = plans.revision(revId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_plan", revId)));
        Optional<TestPlanRepository.Head> headOpt = plans.head(rev.projectId(), rev.milestoneId());
        TestPlanRepository.Head head = headOpt.isPresent() ? headOpt.orElseThrow() : null;
        Optional<TestPlanRepository.Decision> decisionOpt = plans.decision(rev.id());
        TestPlanRepository.Decision decision = decisionOpt.isPresent() ? decisionOpt.orElseThrow() : null;
        Map<String, String> milestoneNames = milestoneRepo.names(List.of(rev.milestoneId()));
        RevisionItemView view = revisionView(rev, milestoneNames, head, decision);

        DiffsFilterKey key = new DiffsFilterKey("diffs", revId);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, key).map(Cursors.Position::id).orElse("");
        List<TestPlanRepository.Diff> rawDiffs = plans.diffs(revId, after, limit + 1);
        boolean truncated = rawDiffs.size() > limit;
        List<TestPlanRepository.Diff> slice = truncated ? rawDiffs.subList(0, limit) : rawDiffs;
        String nextCursor = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null, slice.getLast().caseId())
                : null;
        Map<String, TestPlanRepository.Case> cases = slice.isEmpty() ? Map.of()
                : plans.cases(slice.stream().map(TestPlanRepository.Diff::caseId).toList());
        List<DiffItemView> diffViews = slice.stream().map(d -> {
            TestPlanRepository.Case c = cases.get(d.caseId());
            return new DiffItemView(d.caseId(), c == null ? d.caseId() : c.caseKey(),
                    c == null ? null : c.displayName(), d.change().name());
        }).toList();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("revision", view);
        model.put("projectId", rev.projectId());
        model.put("projectName", choices.projectName(rev.projectId()));
        model.put("diffsPage", new Page<>(diffViews, truncated, nextCursor));
        model.put("decisionOperationKey", refused != null && refused.operationKey() != null
                ? refused.operationKey() : UUID.randomUUID().toString());
        if (refused != null) {
            model.put("decisionForm", refused);
            model.put("decisionFailed", true);
        }
        putNavForProject(model, rev.projectId());

        Stream<String> authors = decision == null ? Stream.of(rev.createdBy())
                : Stream.of(rev.createdBy(), decision.decidedBy());
        return new PageModel(model, pageSessions.of(authors.filter(Objects::nonNull)));
    }

    /** Test runs list ({@code GET /tests/runs}). */
    @Transactional(readOnly = true)
    public ListView<RunItemView> runs(RunListRequest req) {
        ProjectChoice choice = selectProject(req.project());
        boolean enabled = isTestsEnabled(choice);
        Map<String, Object> data = new LinkedHashMap<>();
        putNav(data, choice, enabled);
        if (!enabled || choice.selected() == null) {
            return new ListView<>(choice, false, data, new Page<>(List.of(), false, null), List.of());
        }
        String project = choice.selected();
        List<MilestoneService.Milestone> projectMilestones = milestones.list(project, true).reversed();
        Map<String, String> milestoneNames = new LinkedHashMap<>();
        projectMilestones.forEach(m -> milestoneNames.put(m.id(), m.name()));
        String milestoneId = cleanOptional(req.milestoneId(), 200);
        if (milestoneId != null && !milestoneNames.containsKey(milestoneId)) {
            milestoneNames.put(milestoneId, milestoneId);
        }
        TestRunState state = parseRunState(req.state());
        TestRunSource source = parseRunSource(req.source());

        RunsFilterKey key = new RunsFilterKey("runs", project, milestoneId, state == null ? null : state.name(),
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
                : ingests.latestOfRuns(failedRunIds);
        boolean ciGateOff = isCiGateOff(project);
        List<RunItemView> items = slice.stream()
                .map(r -> runView(r, milestoneNames, ingestByRun.get(r.id()), ciGateOff)).toList();

        data.put("milestones", projectMilestones);
        data.put("runStates", List.of(TestRunState.values()));
        data.put("runSources", List.of(TestRunSource.values()));
        return new ListView<>(choice, true, data, new Page<>(items, truncated, nextCursor),
                pageSessions.of(items.stream().map(RunItemView::createdBy)));
    }

    /** Single test run detail ({@code GET /tests/runs/{id}}) with shards, ingest error, and keyset-paged results. */
    @Transactional(readOnly = true)
    public PageModel runDetail(RunDetailRequest req) {
        String runId = TestRunId.of(req.id() == null ? null : req.id().strip()).value();
        TestRunRepository.Run run = runs.run(runId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_run", runId)));
        TestOutcome outcome = parseOutcome(req.outcome());
        String q = cleanQuery("q", req.q());
        Map<String, String> milestoneNames = milestoneRepo.names(List.of(run.milestoneId()));
        Optional<TestIngestRepository.Ingest> ingestOpt = ingests.ofRun(runId);
        TestIngestRepository.Ingest ingest = ingestOpt.isPresent() ? ingestOpt.orElseThrow() : null;
        RunItemView runView = runView(run, milestoneNames, ingest, isCiGateOff(run.projectId()));

        List<ShardView> shards = runs.shardsOf(runId).stream()
                .map(s -> new ShardView(s.shardNo(), s.payloadSha256(), s.rowCount())).toList();

        RunResultsFilterKey key = new RunResultsFilterKey("run_results", runId, req.unmetOnly(),
                outcome == null ? null : outcome.name(), q);
        String after = cursors.decode(req.cursor(), PageCursor.Kind.TESTS, key).map(Cursors.Position::id).orElse("");
        List<TestRunRepository.Result> rawResults = runs.resultPage(runId, after, req.unmetOnly(), outcome, q,
                req.limit() + 1);
        boolean truncated = rawResults.size() > req.limit();
        List<TestRunRepository.Result> slice = truncated ? rawResults.subList(0, req.limit()) : rawResults;
        String nextCursor = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null, slice.getLast().caseId())
                : null;
        Map<String, TestPlanRepository.Case> cases = slice.isEmpty() ? Map.of()
                : plans.cases(slice.stream().map(TestRunRepository.Result::caseId).toList());
        List<RunResultView> resultViews = slice.stream().map(r -> {
            TestPlanRepository.Case c = cases.get(r.caseId());
            return new RunResultView(r.caseId(), c == null ? r.caseId() : c.caseKey(),
                    c == null ? null : c.displayName(), r.shardNo(), r.outcome().name(), r.flaky(), r.attempts(),
                    r.durationMs(), r.message());
        }).toList();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("run", runView);
        model.put("projectId", run.projectId());
        model.put("projectName", choices.projectName(run.projectId()));
        model.put("shards", shards);
        model.put("outcomes", List.of(TestOutcome.values()));
        model.put("resultsPage", new Page<>(resultViews, truncated, nextCursor));
        putNavForProject(model, run.projectId());
        return new PageModel(model, pageSessions.of(Stream.of(run.createdBy())));
    }

    private PlanSummaryView planSummary(String project, String milestoneId, String milestoneName,
            TestPlanRepository.Head head) {
        int heldCount = plans.pendingHeldCount(project, milestoneId);
        if (head == null || head.headRevId() == null) {
            return new PlanSummaryView(milestoneId, milestoneName, false, null, 0, 0, 0, 0, 0, 0, heldCount, List.of(),
                    false);
        }
        Optional<TestRunRepository.Summary> summary = runs.summary(project, milestoneId);
        int members = summary.map(TestRunRepository.Summary::members).orElse(0);
        int met = summary.map(TestRunRepository.Summary::pass).orElse(0);
        int failed = summary.map(TestRunRepository.Summary::fail).orElse(0);
        int notRun = summary.map(TestRunRepository.Summary::notRun).orElse(0);
        int waived = summary.map(TestRunRepository.Summary::waived).orElse(0);
        int unmet = Math.max(0, members - met - waived);
        List<TestStandings.UnmetCase> found = standings.unmetPreview(project, milestoneId, UNMET_PREVIEW_LIMIT + 1);
        boolean more = found.size() > UNMET_PREVIEW_LIMIT;
        List<UnmetCaseView> preview = (more ? found.subList(0, UNMET_PREVIEW_LIMIT) : found).stream()
                .map(c -> new UnmetCaseView(c.caseId(), c.key(), c.displayName(), c.standing().name())).toList();
        return new PlanSummaryView(milestoneId, milestoneName, true, head.headRevId(), members, met, failed, notRun,
                waived, unmet, heldCount, preview, more);
    }

    private ProjectChoice selectProject(String requested) {
        List<ProjectView> all = choices.projects();
        if (requested != null && !requested.isBlank()) {
            return ChoiceLists.activeOf(all, requested.strip());
        }
        Optional<ProjectView> firstEnabled = all.stream().filter(p -> p.active() && p.testsEnabled()).findFirst();
        if (firstEnabled.isPresent()) {
            return ChoiceLists.activeOf(all, firstEnabled.orElseThrow().id());
        }
        return ChoiceLists.activeOf(all, null);
    }

    private boolean isTestsEnabled(ProjectChoice choice) {
        return choice.selectedProject() != null && choice.selectedProject().testsEnabled();
    }

    private boolean isCiGateOff(String project) {
        ProjectAttributes attrs = attributes.of(project);
        return attrs.definition("test_ci_gate").isPresent() && !attrs.flag("test_ci_gate");
    }

    private void putNav(Map<String, Object> model, ProjectChoice choice, boolean enabled) {
        model.put("showTestTabs", enabled);
        model.put("testsNavProject", choice.selected());
        model.put("testsDisabledNotice", !enabled && choice.selected() != null);
    }

    private void putNavForProject(Map<String, Object> model, String project) {
        boolean enabled = attributes.of(project).testsEnabled();
        model.put("showTestTabs", enabled);
        model.put("testsNavProject", project);
        model.put("testsDisabledNotice", !enabled);
    }

    private static CaseItemView caseView(TestPlanRepository.Case c) {
        List<String> tags = c.tags() == null || c.tags().isEmpty() ? List.of()
                : List.copyOf(new ArrayList<>(Arrays.asList(c.tags().split(","))));
        boolean manual = Objects.equals(ConsoleTestCaseOperation.MANUAL_FIRST_REV, c.firstRevId());
        return new CaseItemView(c.id(), c.caseNo(), c.caseKey(), c.framework(), c.displayName(), c.sourcePath(), tags,
                c.firstRevId(), manual, c.state(), c.createdBy(), c.createdAt());
    }

    private static RevisionItemView revisionView(TestPlanRepository.Revision r, Map<String, String> milestoneNames,
            TestPlanRepository.Head head, TestPlanRepository.Decision decision) {
        TestPlanState effective = decision != null ? decision.decision() : r.state();
        boolean isHead = head != null && Objects.equals(r.id(), head.headRevId());
        boolean awaiting = r.state() == TestPlanState.HELD && decision == null;
        long headVersion = head == null ? 0L : head.version();
        boolean publishable = awaiting && (head == null ? r.parentRevId() == null
                : Objects.equals(r.parentRevId(), head.headRevId()));
        DecisionView decView = decision == null ? null
                : new DecisionView(decision.decision().name(), decision.reason(), decision.decidedBy(),
                        decision.decidedAt());
        return new RevisionItemView(r.id(), r.revNo(), r.milestoneId(),
                milestoneNames.getOrDefault(r.milestoneId(), r.milestoneId()), r.parentRevId(), r.sourceRef(),
                r.members(), r.added(), r.removed(), r.renamed(), r.disabled(), r.state().name(), effective.name(),
                r.heldReason(), r.createdBy(), r.createdAt(), isHead, decView, awaiting, headVersion, publishable);
    }

    private static WaiverItemView waiverView(TestWaiverRepository.Waiver w, Map<String, String> milestoneNames,
            String caseId, String caseKey, String operationKey) {
        return new WaiverItemView(w.id(), w.projectId(), w.milestoneId(),
                milestoneNames.getOrDefault(w.milestoneId(), w.milestoneId()), caseId, caseKey, w.planRevId(),
                w.kind().name(), w.state().name(), w.reason(), w.requestedBy(), w.requestedAt(), w.decidedBy(),
                w.decidedAt(), w.decideReason(), w.version(), w.state() == TestWaiverState.REQUESTED, operationKey);
    }

    private static RunItemView runView(TestRunRepository.Run r, Map<String, String> milestoneNames,
            TestIngestRepository.Ingest ingest, boolean ciGateOff) {
        IngestErrorView error = ingest != null && (r.state() == TestRunState.FAILED_IMPORT || ingest.errorText() != null)
                ? new IngestErrorView(ingest.id(), ingest.format().name(), ingest.state().name(), ingest.errorLine(),
                        ingest.errorText())
                : null;
        boolean excluded = ciGateOff && r.source() == TestRunSource.CI;
        return new RunItemView(r.id(), r.runNo(), r.milestoneId(),
                milestoneNames.getOrDefault(r.milestoneId(), r.milestoneId()), r.planRevId(), r.runKey(),
                r.environment(), r.source().name(), r.ciSubject(), r.ciRef(), r.ciCommit(), r.expectedShards(),
                r.state().name(), r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(),
                r.publishedAt(), error, excluded);
    }

    private static String cleanQuery(String field, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        if (value.length() > MAX_QUERY_LEN) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_QUERY_LEN));
        }
        return value;
    }

    private static String cleanOptional(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    private static String parseCaseState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.strip().toUpperCase(Locale.ROOT);
        if (!CASE_STATES.contains(upper)) {
            throw ValidationException.invalid("state", ValidationReason.UNKNOWN_VALUE, List.of("ACTIVE", "RETIRED"),
                    raw);
        }
        return upper;
    }

    private static TestPlanState parsePlanState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("revState", raw, TestPlanState.values());
    }

    private static TestWaiverState parseWaiverState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("waiverState", raw, TestWaiverState.values());
    }

    private static TestRunState parseRunState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("state", raw, TestRunState.values());
    }

    private static TestRunSource parseRunSource(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("source", raw, TestRunSource.values());
    }

    private static TestOutcome parseOutcome(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("outcome", raw, TestOutcome.values());
    }

    private static Instant parseCursorInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, e);
        }
    }
}
