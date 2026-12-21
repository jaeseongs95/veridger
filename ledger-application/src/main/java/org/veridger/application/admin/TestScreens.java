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
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.ConsoleTestCaseOperation.BulkLinkResult;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;

/**
 * Screen application service for the v17 "Tests & Verifications" console tabs: project-owned test cases
 * ({@code /tests}, {@code /tests/{id}}, {@code /tests/new}), test runs ({@code /tests/runs}, {@code /tests/runs/{id}}),
 * and milestone coverage/waivers ({@code /tests/waivers}).
 */
@Service
@Transactional
public class TestScreens {

    private static final int MAX_QUERY_LEN = 200;
    private static final int DETAIL_LIST_LIMIT = 50;
    private static final int UNMET_PREVIEW_LIMIT = 10;

    /** Request parameters for {@code GET /tests}. */
    public record CaseListRequest(@Nullable String project, @Nullable String milestoneId, @Nullable String kind,
            @Nullable String state, @Nullable String priority, @Nullable String framework, @Nullable String q,
            int limit, @Nullable String cursor) {
    }

    /** Request parameters for {@code GET /tests/waivers}. */
    public record WaiversListRequest(@Nullable String project, @Nullable String milestoneId,
            @Nullable String waiverState, int limit, @Nullable String waiverCursor) {
    }

    /** Request parameters for {@code GET /tests/runs}. */
    public record RunListRequest(@Nullable String project, @Nullable String milestoneId, @Nullable String state,
            @Nullable String source, int limit, @Nullable String cursor) {
    }

    /** Request parameters for {@code GET /tests/runs/{id}}. */
    public record RunDetailRequest(@Nullable String id, boolean unmetOnly, @Nullable String outcome,
            @Nullable String q, int limit, @Nullable String cursor) {
    }

    /** Submitted form values for {@code POST /tests}. */
    public record NewCaseForm(@Nullable String project, @Nullable String kind, @Nullable String title,
            @Nullable String purpose, @Nullable String preconditions, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String priority, @Nullable String testRef,
            @Nullable String framework, @Nullable String sourcePath, @Nullable String tags,
            List<String> milestoneIds, @Nullable String operationKey) {

        public NewCaseForm(@Nullable String project, @Nullable String kind, @Nullable String title,
                @Nullable String purpose, @Nullable String preconditions, @Nullable String steps,
                @Nullable String expectedResult, @Nullable String priority, @Nullable String testRef,
                @Nullable String framework, @Nullable String sourcePath, @Nullable String tags,
                @Nullable List<String> milestoneIds, @Nullable String operationKey) {
            this.project = project;
            this.kind = kind;
            this.title = title;
            this.purpose = purpose;
            this.preconditions = preconditions;
            this.steps = steps;
            this.expectedResult = expectedResult;
            this.priority = priority;
            this.testRef = testRef;
            this.framework = framework;
            this.sourcePath = sourcePath;
            this.tags = tags;
            this.milestoneIds = milestoneIds == null ? List.of() : List.copyOf(milestoneIds);
            this.operationKey = operationKey;
        }

        /** The same form with another operation key: the one its page shows again after a refusal. */
        NewCaseForm withOperationKey(@Nullable String key) {
            return new NewCaseForm(project, kind, title, purpose, preconditions, steps, expectedResult, priority,
                    testRef, framework, sourcePath, tags, milestoneIds, key);
        }
    }

    /** Submitted form values for {@code POST /tests/{id}/edit}. */
    public record EditCaseForm(@Nullable String projectId, @Nullable String id, @Nullable Long expectedVersion,
            @Nullable String title, @Nullable String purpose, @Nullable String preconditions,
            @Nullable String steps, @Nullable String expectedResult, @Nullable String priority,
            @Nullable String testRef, @Nullable String framework, @Nullable String sourcePath,
            @Nullable String tags, @Nullable String state, @Nullable String reason, @Nullable String operationKey) {
    }

    /** Submitted form values for {@code POST /tests/waivers/{id}/decision}. */
    public record WaiverDecisionForm(@Nullable String waiverId, @Nullable String decision,
            @Nullable Long expectedVersion, @Nullable String reason, @Nullable String operationKey,
            @Nullable String returnProject, @Nullable String returnMilestoneId) {

        /** The same form with another operation key: the one its page shows again after a refusal. */
        WaiverDecisionForm withOperationKey(@Nullable String key) {
            return new WaiverDecisionForm(waiverId, decision, expectedVersion, reason, key, returnProject,
                    returnMilestoneId);
        }
    }

    /** Result counts and authoritative target returned by bulk-link or carry-over actions on {@code /tests/waivers}. */
    public record BulkLinkView(String projectId, String milestoneId, int linkedCount, int skippedCount) {
    }

    /** Outcome returned after deciding a waiver so the controller redirects back to {@code /tests/waivers}. */
    public record WaiverDecisionOutcome(@Nullable String projectId, @Nullable String milestoneId, String decision) {
    }

    /** Result of resolving {@code GET /tests/{id}}: either a page model or a 302 redirect target for a pre-v17 id. */
    public record CaseDetailResult(@Nullable PageModel page, @Nullable String redirectToId) {
    }

    /** One milestone chip linked to a case. */
    public record CaseMilestoneView(String milestoneId, String milestoneName, boolean disabled, long linkedSeq) {
    }

    /** One catalog case row (used in both list and detail views). */
    public record CaseItemView(String id, String projectId, String kindCode, long caseNo, String title, String purpose,
            @Nullable String preconditions, @Nullable String steps, @Nullable String expectedResult,
            @Nullable String priority, @Nullable String testRef, @Nullable String framework,
            @Nullable String sourcePath, List<String> tags, @Nullable String priorId, boolean unbackfilled,
            boolean manualCase, String state, long version,
            List<CaseMilestoneView> milestones, String createdBy, Instant createdAt, String updatedBy,
            Instant updatedAt) {
    }

    /** One rename alias row on a case detail page. */
    public record CaseAliasView(String oldCaseId, String newCaseId, String recordedBy, Instant recordedAt,
            boolean incoming) {
    }

    /** One issue or task whose scope includes a case. */
    public record CaseScopeOwnerView(String entity, String id) {
    }

    /** One published result row on a case detail page. */
    public record CaseResultView(String runId, long runNo, String milestoneId, String milestoneName,
            String outcome, boolean flaky, int attempts, @Nullable Long durationMs, @Nullable String message,
            Instant runAt) {
    }

    /** One case waiver row. */
    public record WaiverItemView(String id, String projectId, String milestoneId, String milestoneName, String caseId,
            String caseTitle, @Nullable String testRef, String kind, String state, String reason, String requestedBy,
            Instant requestedAt, @Nullable String decidedBy, @Nullable Instant decidedAt,
            @Nullable String decideReason, long version, boolean awaitingDecision, @Nullable String operationKey) {
    }

    /** One unmet case shown in the milestone coverage summary. */
    public record UnmetCaseView(String caseId, String kindCode, String title, @Nullable String testRef,
            String standing) {
    }

    /** Current milestone coverage summary shown on {@code /tests/waivers}. */
    public record MilestoneSummaryView(String milestoneId, String milestoneName, boolean hasCases, int members, int met,
            int failed, int notRun, int waived, int unmet, List<UnmetCaseView> unmetPreview, boolean hasMoreUnmet) {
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

    /** One test result row on a run detail page. */
    public record RunResultView(String caseId, @Nullable String kindCode, String title, @Nullable String testRef,
            int shardNo, String outcome, boolean flaky, int attempts, @Nullable Long durationMs,
            @Nullable String message) {
    }

    /** Screen result wrapper for a list view whose paging links are built by {@code TestPages}. */
    public record ListView<T>(ProjectChoice choice, boolean testsEnabled, Map<String, @Nullable Object> data,
            Page<T> page, List<LedgerSession> sessions) {
    }

    private record CasesFilterKey(String kind, String project, @Nullable String milestoneId,
            @Nullable String caseKind, @Nullable String state, @Nullable String priority, @Nullable String framework,
            @Nullable String q) {
    }

    private record CaseResultsFilterKey(String kind, String caseId) {
    }

    private record WaiversFilterKey(String kind, String project, @Nullable String milestoneId,
            @Nullable String state) {
    }

    private record RunsFilterKey(String kind, String project, @Nullable String milestoneId, @Nullable String state,
            @Nullable String source) {
    }

    private record RunResultsFilterKey(String kind, String runId, boolean unmetOnly, @Nullable String outcome,
            @Nullable String q) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final MilestoneRepository milestoneRepo;
    private final ProjectAttributeService attributes;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestScopeRepository scopes;
    private final TestWaiverRepository waivers;
    private final TestIngestRepository ingests;
    private final TestStandings standings;
    private final Cursors cursors;
    private final PageSessions pageSessions;
    private final ConsoleTestService consoleTests;

    public TestScreens(ChoiceLists choices, MilestoneService milestones, MilestoneRepository milestoneRepo,
            ProjectAttributeService attributes, TestCaseRepository caseRepo, TestRunRepository runs,
            TestScopeRepository scopes, TestWaiverRepository waivers, TestIngestRepository ingests,
            TestStandings standings, Cursors cursors, PageSessions pageSessions, ConsoleTestService consoleTests) {
        this.choices = choices;
        this.milestones = milestones;
        this.milestoneRepo = milestoneRepo;
        this.attributes = attributes;
        this.caseRepo = caseRepo;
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
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        putNav(data, choice, enabled);
        if (!enabled || choice.selected() == null) {
            return new ListView<>(choice, false, data, new Page<>(List.of(), false, null), List.of());
        }
        String project = choice.selected();
        List<MilestoneService.Milestone> projectMilestones = milestones.list(project, true).reversed();
        Map<String, String> milestoneNames = new LinkedHashMap<>();
        projectMilestones.forEach(m -> milestoneNames.put(m.id(), m.name()));
        String milestoneId = cleanOptional(req.milestoneId(), 200);
        String caseKind = parseKindFilter(req.kind());
        TestCaseState state = parseCaseState(req.state());
        TestCasePriority priority = parsePriority(req.priority());
        String framework = cleanOptional(req.framework(), 32);
        String q = cleanQuery(req.q());

        CasesFilterKey key = new CasesFilterKey("cases", project, milestoneId, caseKind,
                state == null ? null : state.token(), priority == null ? null : priority.token(), framework, q);
        long afterNo = cursors.decode(req.cursor(), PageCursor.Kind.TESTS, key).map(Cursors.Position::number)
                .orElse(0L);
        List<TestCaseRepository.Case> found = caseRepo.casePage(project, milestoneId, caseKind, state, priority,
                framework, q, afterNo, req.limit() + 1);
        boolean truncated = found.size() > req.limit();
        List<TestCaseRepository.Case> slice = truncated ? found.subList(0, req.limit()) : found;
        Map<String, List<TestCaseRepository.CaseMilestone>> msByCase = slice.isEmpty() ? Map.of()
                : caseRepo.milestonesByCases(project, slice.stream().map(TestCaseRepository.Case::id).toList());
        List<CaseItemView> items = slice.stream()
                .map(c -> caseView(c, msByCase.getOrDefault(c.id(), List.of()), milestoneNames)).toList();
        String next = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null,
                Long.toString(slice.getLast().caseNo())) : null;

        data.put("milestones", projectMilestones);
        data.put("caseKinds", choices.codes(CodeGroup.TEST_CASE_KIND));
        data.put("frameworks", caseRepo.frameworks(project));
        data.put("caseStates", Tokens.allowed(TestCaseState.values()));
        data.put("priorities", List.of(TestCasePriority.values()));
        return new ListView<>(choice, true, data, new Page<>(items, truncated, next),
                pageSessions.of(items.stream().map(CaseItemView::createdBy)));
    }

    /** Single test case detail ({@code GET /tests/{id}}); redirects 302 to the canonical v17 id if queried by pre-v17 {@code prior_id}. */
    @Transactional(readOnly = true)
    public CaseDetailResult caseDetail(@Nullable String id, int limit, @Nullable String cursor) {
        String raw = id == null ? null : id.strip();
        if (TestCaseId.isPreV17Format(raw)) {
            Optional<TestCaseRepository.Case> migrated = caseRepo.findByPriorId(raw);
            if (migrated.isPresent()) {
                TestCaseRepository.Case found = migrated.orElseThrow();
                if (TestCaseId.isValid(found.id()) && !Objects.equals(found.id(), raw)) {
                    return new CaseDetailResult(null, found.id());
                }
                return new CaseDetailResult(caseDetailModel(found.id(), limit, cursor, null), null);
            }
            throw new LookupException(LookupCode.NOT_FOUND, List.of("test_case", raw));
        }
        String canonical = TestCaseId.of(raw).value();
        return new CaseDetailResult(caseDetailModel(canonical, limit, cursor, null), null);
    }

    /** Updates a test case from the detail page edit modal. */
    public String editCase(OwnerIdentity owner, EditCaseForm form, FailurePage<PageModel> failure) {
        String canonical = resolveMutableCaseId(form.id());
        failure.show(() -> caseDetailModel(canonical, DETAIL_LIST_LIMIT, null, form));
        String key = FormOperationKey.required(form.operationKey());
        return consoleTests.editCase(owner, new EditCaseCommand(form.projectId(), canonical, form.expectedVersion(),
                form.title(), form.purpose(), form.preconditions(), form.steps(), form.expectedResult(),
                form.priority(), form.testRef(), form.framework(), form.sourcePath(), form.tags(), form.state(),
                form.reason(), key)).id();
    }

    /** Links or unlinks a single case and milestone from the detail page sidebar. */
    public String changeCaseMilestone(OwnerIdentity owner, @Nullable String caseId, String milestoneId,
            boolean remove, @Nullable String operationKey, FailurePage<PageModel> failure) {
        String canonical = resolveMutableCaseId(caseId);
        failure.show(() -> caseDetailModel(canonical, DETAIL_LIST_LIMIT, null, null));
        consoleTests.changeCaseMilestone(owner, canonical, milestoneId, remove,
                FormOperationKey.required(operationKey));
        return canonical;
    }

    /** Resolves a canonical v17 case id or a migrated pre-v17 prior id, refusing unbackfilled rows explicitly. */
    private String resolveMutableCaseId(@Nullable String rawId) {
        String raw = rawId == null ? null : rawId.strip();
        if (TestCaseId.isPreV17Format(raw)) {
            Optional<TestCaseRepository.Case> found = caseRepo.findByPriorId(raw);
            if (found.isEmpty()) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("test_case", raw));
            }
            String target = found.orElseThrow().id();
            if (!TestCaseId.isValid(target)) {
                throw new InfrastructureException(InfrastructureCode.SCHEMA_PENDING,
                        List.of("17", "test_case backfill"));
            }
            return target;
        }
        return TestCaseId.of(raw).value();
    }

    private PageModel caseDetailModel(String canonical, int limit, @Nullable String cursor,
            @Nullable EditCaseForm failedEdit) {
        TestCaseRepository.Case found = caseRepo.findCase(canonical)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", canonical)));
        String project = found.projectId();

        List<TestCaseRepository.CaseAlias> rawAliases = caseRepo.aliasesByCase(project, canonical);
        List<CaseAliasView> aliasViews = rawAliases.stream()
                .map(a -> new CaseAliasView(a.oldCaseId(), a.newCaseId(), a.recordedBy(), a.recordedAt(),
                        Objects.equals(canonical, a.newCaseId())))
                .toList();
        List<TestCaseRepository.CaseMilestone> rawMilestones = caseRepo.caseMilestones(project, canonical);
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
        rawMilestones.forEach(m -> milestoneIds.add(m.milestoneId()));
        rawWaivers.forEach(w -> milestoneIds.add(w.milestoneId()));
        resultSlice.forEach(e -> milestoneIds.add(e.getKey().milestoneId()));
        Map<String, String> milestoneNames = milestoneIds.isEmpty() ? Map.of() : milestoneRepo.names(milestoneIds);

        CaseItemView caseView = caseView(found, rawMilestones, milestoneNames);
        Set<String> linkedIds = new LinkedHashSet<>();
        rawMilestones.forEach(m -> linkedIds.add(m.milestoneId()));
        List<MilestoneService.Milestone> availableMilestones = milestones.list(project, false).reversed().stream()
                .filter(m -> !linkedIds.contains(m.id())).toList();

        List<CaseScopeOwnerView> ownerViews = rawOwners.stream()
                .map(o -> new CaseScopeOwnerView(o.entity().toLowerCase(Locale.ROOT), o.id())).toList();
        List<WaiverItemView> waiverViews = rawWaivers.stream()
                .map(w -> waiverView(w, milestoneNames, canonical, found.title(), found.testRef(), null)).toList();
        List<CaseResultView> resultViews = resultSlice.stream().map(e -> {
            TestRunRepository.Run r = e.getKey();
            TestRunRepository.Result res = e.getValue();
            return new CaseResultView(r.id(), r.runNo(), r.milestoneId(),
                    milestoneNames.getOrDefault(r.milestoneId(), r.milestoneId()), res.outcome().name(),
                    res.flaky(), res.attempts(), res.durationMs(), res.message(),
                    r.publishedAt() != null ? r.publishedAt() : r.createdAt());
        }).toList();

        EditCaseForm editForm = failedEdit != null
                ? new EditCaseForm(project, found.id(), found.version(), failedEdit.title(), failedEdit.purpose(),
                        failedEdit.preconditions(), failedEdit.steps(), failedEdit.expectedResult(),
                        failedEdit.priority(), failedEdit.testRef(), failedEdit.framework(),
                        failedEdit.sourcePath(), failedEdit.tags(), failedEdit.state(), failedEdit.reason(),
                        FormOperationKey.forForm(failedEdit.operationKey()))
                : new EditCaseForm(project, found.id(), found.version(), found.title(), found.purpose(),
                        found.preconditions(), found.steps(), found.expectedResult(),
                        found.priority() == null ? "" : found.priority().token(), found.testRef(), found.framework(),
                        found.sourcePath(), found.tags(), found.state().token(), "", FormOperationKey.fresh());
        Map<String, String> unlinkKeys = new LinkedHashMap<>();
        rawMilestones.forEach(m -> unlinkKeys.put(m.milestoneId(), FormOperationKey.fresh()));

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("testCase", caseView);
        model.put("caseUnbackfilled", caseView.unbackfilled());
        model.put("editForm", editForm);
        model.put("editFormFailed", failedEdit != null);
        model.put("projectName", choices.projectName(project));
        model.put("availableMilestones", availableMilestones);
        model.put("milestoneLinkOperationKey", FormOperationKey.fresh());
        model.put("milestoneUnlinkOperationKeys", unlinkKeys);
        model.put("priorities", List.of(TestCasePriority.values()));
        model.put("caseStates", List.of(TestCaseState.values()));
        model.put("aliases", aliasViews);
        model.put("scopeOwners", ownerViews);
        model.put("caseWaivers", waiverViews);
        model.put("resultsPage", new Page<>(resultViews, truncated, nextCursor));
        putNavForProject(model, project);

        Stream<String> authors = Stream.of(Stream.of(found.createdBy(), found.updatedBy()),
                rawWaivers.stream().map(TestWaiverRepository.Waiver::requestedBy),
                rawWaivers.stream().map(TestWaiverRepository.Waiver::decidedBy)).flatMap(s -> s)
                .filter(Objects::nonNull);
        return new PageModel(model, pageSessions.of(authors));
    }

    /** New test case form ({@code GET /tests/new}). */
    @Transactional(readOnly = true)
    public PageModel newCaseForm(@Nullable String requestedProject) {
        return newCaseFormModel(requestedProject, null);
    }

    /** Creates a test case ({@code POST /tests}); on error re-renders the form with submitted values. */
    public String createCase(OwnerIdentity owner, NewCaseForm form, FailurePage<PageModel> failure) {
        failure.show(() -> newCaseFormModel(form.project(),
                form.withOperationKey(FormOperationKey.forForm(form.operationKey()))));
        String key = FormOperationKey.required(form.operationKey());
        return consoleTests.createCase(owner, new CreateCaseCommand(form.project(), form.kind(), form.title(),
                form.purpose(), form.preconditions(), form.steps(), form.expectedResult(), form.priority(),
                form.testRef(), form.framework(), form.sourcePath(), form.tags(), form.milestoneIds(), key)).id();
    }

    private PageModel newCaseFormModel(@Nullable String requestedProject, @Nullable NewCaseForm submitted) {
        ProjectChoice choice = selectProject(requestedProject);
        boolean enabled = isTestsEnabled(choice);
        List<ProjectView> enabledProjects = choice.projects().stream().filter(ProjectView::testsEnabled).toList();
        List<MilestoneService.Milestone> activeMilestones = enabled && choice.selected() != null
                ? milestones.list(choice.selected(), false).reversed() : List.of();
        List<CodeView> kinds = choices.codes(CodeGroup.TEST_CASE_KIND);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        model.put("enabledProjects", enabledProjects);
        model.put("testsEnabled", enabled);
        model.put("activeMilestones", activeMilestones);
        model.put("caseKinds", kinds);
        model.put("priorities", List.of(TestCasePriority.values()));
        model.put("caseForm", submitted != null ? submitted
                : new NewCaseForm(choice.selected(), "MANUAL", "", "", "", "", "", "", "", "", "", "", List.of(),
                        FormOperationKey.fresh()));
        putNav(model, choice, enabled);
        return PageModel.of(model);
    }

    /** Milestone coverage summary, bulk-link tools, and case waivers ({@code GET /tests/waivers}). */
    @Transactional(readOnly = true)
    public ListView<WaiverItemView> waivers(WaiversListRequest req) {
        return waiversView(req, null, null, null, null);
    }

    /** Approves or rejects a requested waiver from {@code /tests/waivers}. */
    public WaiverDecisionOutcome decideWaiver(OwnerIdentity owner, WaiverDecisionForm form, int limit,
            FailurePage<ListView<WaiverItemView>> failure) {
        String rawReturnMs = cleanOptional(form.returnMilestoneId(), 200);
        failure.show(() -> {
            String fallbackProject = waivers.find(form.waiverId())
                    .map(TestWaiverRepository.Waiver::projectId)
                    .orElse(form.returnProject());
            return waiversView(new WaiversListRequest(fallbackProject, rawReturnMs, null, limit, null),
                    form.waiverId(), form.withOperationKey(FormOperationKey.forForm(form.operationKey())), null, null);
        });
        var applied = consoleTests.decideWaiver(owner, FormOperationKey.required(form.operationKey()),
                form.waiverId(), form.decision(), form.expectedVersion(), form.reason());
        Optional<String> decidedProject = waivers.find(form.waiverId())
                .map(TestWaiverRepository.Waiver::projectId);
        String authoritativeProject = decidedProject.orElse("");
        String validMilestoneId = null;
        if (decidedProject.isPresent() && rawReturnMs != null) {
            boolean existsInProject = milestones.list(authoritativeProject, true).stream()
                    .anyMatch(m -> Objects.equals(m.id(), rawReturnMs));
            if (existsInProject) {
                validMilestoneId = rawReturnMs;
            }
        }
        return new WaiverDecisionOutcome(decidedProject.isPresent() ? authoritativeProject : null,
                validMilestoneId, applied.to());
    }

    /** Bulk links all active project cases to a milestone from {@code /tests/waivers}. */
    public BulkLinkView bulkLinkActiveCases(OwnerIdentity owner, String projectId, String milestoneId,
            @Nullable String operationKey, int limit, FailurePage<ListView<WaiverItemView>> failure) {
        failure.show(() -> waiversView(new WaiversListRequest(projectId, milestoneId, null, limit, null), null, null,
                FormOperationKey.forForm(operationKey), null));
        BulkLinkResult result = consoleTests.bulkLinkActiveCases(owner, projectId, milestoneId,
                FormOperationKey.required(operationKey));
        return new BulkLinkView(result.projectId(), result.milestoneId(), result.linkedCount(), result.skippedCount());
    }

    /** Carries over active enabled cases from another milestone from {@code /tests/waivers}. */
    public BulkLinkView carryOverCases(OwnerIdentity owner, String projectId, String fromMilestoneId,
            String toMilestoneId, @Nullable String operationKey, int limit,
            FailurePage<ListView<WaiverItemView>> failure) {
        failure.show(() -> waiversView(new WaiversListRequest(projectId, toMilestoneId, null, limit, null), null, null,
                null, FormOperationKey.forForm(operationKey)));
        BulkLinkResult result = consoleTests.carryOverCases(owner, projectId, fromMilestoneId, toMilestoneId,
                FormOperationKey.required(operationKey));
        return new BulkLinkView(result.projectId(), result.milestoneId(), result.linkedCount(), result.skippedCount());
    }

    private ListView<WaiverItemView> waiversView(WaiversListRequest req, @Nullable String failedWaiverId,
            @Nullable WaiverDecisionForm failedWaiverForm, @Nullable String failedBulkLinkOpKey,
            @Nullable String failedCarryOverOpKey) {
        ProjectChoice choice = selectProject(req.project());
        boolean enabled = isTestsEnabled(choice);
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        putNav(data, choice, enabled);
        if (!enabled || choice.selected() == null) {
            return new ListView<>(choice, false, data, new Page<>(List.of(), false, null), List.of());
        }
        String project = choice.selected();
        List<MilestoneService.Milestone> projectMilestones = milestones.list(project, true).reversed();
        List<MilestoneService.Milestone> activeMilestones = milestones.list(project, false).reversed();
        Map<String, String> milestoneNames = new LinkedHashMap<>();
        projectMilestones.forEach(m -> milestoneNames.put(m.id(), m.name()));
        String milestoneId = cleanOptional(req.milestoneId(), 200);
        if (milestoneId != null && !milestoneNames.containsKey(milestoneId)) {
            milestoneNames.put(milestoneId, milestoneId);
        }
        TestWaiverState waiverState = parseWaiverState(req.waiverState());

        WaiversFilterKey waiverKey = new WaiversFilterKey("waivers", project, milestoneId,
                waiverState == null ? null : waiverState.name());
        Optional<Cursors.Position> waiverPos = cursors.decode(req.waiverCursor(), PageCursor.Kind.TESTS, waiverKey);
        Instant beforeAt = waiverPos.isPresent() ? parseCursorInstant(waiverPos.orElseThrow().sortKey()) : null;
        String beforeWaiverId = waiverPos.isPresent() ? waiverPos.orElseThrow().id() : null;
        List<TestWaiverRepository.Waiver> rawWaivers = waivers.waiverPage(project, milestoneId, waiverState, beforeAt,
                beforeWaiverId, req.limit() + 1);
        boolean truncated = rawWaivers.size() > req.limit();
        List<TestWaiverRepository.Waiver> slice = truncated ? rawWaivers.subList(0, req.limit()) : rawWaivers;
        String nextCursor = truncated ? cursors.encode(PageCursor.Kind.TESTS, waiverKey,
                slice.getLast().requestedAt().toString(), slice.getLast().id()) : null;

        Map<String, TestCaseRepository.Case> waiverCases = slice.isEmpty() ? Map.of()
                : caseRepo.cases(slice.stream().map(TestWaiverRepository.Waiver::caseId).distinct().toList());
        List<WaiverItemView> waiverViews = slice.stream().map(w -> {
            TestCaseRepository.Case c = waiverCases.get(w.caseId());
            String opKey = null;
            if (w.state() == TestWaiverState.REQUESTED) {
                opKey = Objects.equals(failedWaiverId, w.id()) && failedWaiverForm != null
                        ? failedWaiverForm.operationKey() : FormOperationKey.fresh();
            }
            return waiverView(w, milestoneNames, w.caseId(), c == null ? w.caseId() : c.title(),
                    c == null ? null : c.testRef(), opKey);
        }).toList();

        if (milestoneId != null) {
            data.put("milestoneSummary", milestoneSummary(project, milestoneId,
                    milestoneNames.getOrDefault(milestoneId, milestoneId)));
        }
        data.put("milestones", projectMilestones);
        data.put("activeMilestones", activeMilestones);
        data.put("waiverStates", List.of(TestWaiverState.values()));
        data.put("bulkLinkOperationKey", failedBulkLinkOpKey != null ? failedBulkLinkOpKey : FormOperationKey.fresh());
        data.put("carryOverOperationKey", failedCarryOverOpKey != null ? failedCarryOverOpKey : FormOperationKey.fresh());
        if (failedWaiverId != null) {
            data.put("failedWaiverId", failedWaiverId);
            data.put("failedWaiverForm", failedWaiverForm);
        }

        Stream<String> authors = Stream.concat(
                waiverViews.stream().map(WaiverItemView::requestedBy),
                waiverViews.stream().map(WaiverItemView::decidedBy)).filter(Objects::nonNull);
        return new ListView<>(choice, true, data, new Page<>(waiverViews, truncated, nextCursor),
                pageSessions.of(authors));
    }

    /** Test runs list ({@code GET /tests/runs}). */
    @Transactional(readOnly = true)
    public ListView<RunItemView> runs(RunListRequest req) {
        ProjectChoice choice = selectProject(req.project());
        boolean enabled = isTestsEnabled(choice);
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        putNav(data, choice, enabled);
        if (!enabled || choice.selected() == null) {
            return new ListView<>(choice, false, data, new Page<>(List.of(), false, null), List.of());
        }
        String project = choice.selected();
        List<MilestoneService.Milestone> projectMilestones = milestones.list(project, true).reversed();
        Map<String, String> milestoneNames = new LinkedHashMap<>();
        projectMilestones.forEach(m -> milestoneNames.put(m.id(), m.name()));
        String milestoneId = cleanOptional(req.milestoneId(), 200);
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
        String q = cleanQuery(req.q());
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
        Map<String, TestCaseRepository.Case> cases = slice.isEmpty() ? Map.of()
                : caseRepo.cases(slice.stream().map(TestRunRepository.Result::caseId).toList());
        List<RunResultView> resultViews = slice.stream().map(r -> {
            TestCaseRepository.Case c = cases.get(r.caseId());
            return new RunResultView(r.caseId(), c == null ? null : c.kindCode(),
                    c == null ? r.caseId() : c.title(), c == null ? null : c.testRef(), r.shardNo(),
                    r.outcome().name(), r.flaky(), r.attempts(), r.durationMs(), r.message());
        }).toList();

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("run", runView);
        model.put("projectId", run.projectId());
        model.put("projectName", choices.projectName(run.projectId()));
        model.put("shards", shards);
        model.put("outcomes", List.of(TestOutcome.values()));
        model.put("resultsPage", new Page<>(resultViews, truncated, nextCursor));
        putNavForProject(model, run.projectId());
        return new PageModel(model, pageSessions.of(Stream.of(run.createdBy())));
    }

    private MilestoneSummaryView milestoneSummary(String project, String milestoneId, String milestoneName) {
        TestStandings.MilestoneCoverage cov = standings.milestoneCoverage(project, milestoneId, UNMET_PREVIEW_LIMIT);
        if (!cov.hasCases()) {
            return new MilestoneSummaryView(milestoneId, milestoneName, false, 0, 0, 0, 0, 0, 0, List.of(), false);
        }
        List<UnmetCaseView> preview = cov.preview().stream()
                .map(c -> new UnmetCaseView(c.caseId(), c.kindCode(), c.title(), c.testRef(), c.standing().name()))
                .toList();
        return new MilestoneSummaryView(milestoneId, milestoneName, true, cov.members(), cov.met(), cov.failed(),
                cov.notRun(), cov.waived(), cov.unmet(), preview, cov.hasMore());
    }

    private ProjectChoice selectProject(@Nullable String requested) {
        List<ProjectView> all = ChoiceLists.orderDefaultFirst(choices.projects());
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

    private void putNav(Map<String, @Nullable Object> model, ProjectChoice choice, boolean enabled) {
        model.put("showTestTabs", enabled);
        model.put("testsNavProject", choice.selected());
        model.put("testsDisabledNotice", !enabled && choice.selected() != null);
    }

    private void putNavForProject(Map<String, @Nullable Object> model, String project) {
        boolean enabled = attributes.of(project).testsEnabled();
        model.put("showTestTabs", enabled);
        model.put("testsNavProject", project);
        model.put("testsDisabledNotice", !enabled);
    }

    private static CaseItemView caseView(TestCaseRepository.Case c, List<TestCaseRepository.CaseMilestone> linked,
            Map<String, String> milestoneNames) {
        List<String> tags = c.tags() == null || c.tags().isEmpty() ? List.of()
                : List.copyOf(new ArrayList<>(Arrays.asList(c.tags().split(","))));
        List<CaseMilestoneView> msViews = linked.stream()
                .map(m -> new CaseMilestoneView(m.milestoneId(),
                        milestoneNames.getOrDefault(m.milestoneId(), m.milestoneId()), m.disabled(), m.linkedSeq()))
                .toList();
        boolean manual = c.testRef() == null || c.testRef().isBlank();
        boolean unbackfilled = !TestCaseId.isValid(c.id());
        return new CaseItemView(c.id(), c.projectId(), c.kindCode(), c.caseNo(), c.title(), c.purpose(),
                c.preconditions(), c.steps(), c.expectedResult(),
                c.priority() == null ? null : c.priority().token(), c.testRef(), c.framework(), c.sourcePath(), tags,
                c.priorId(), unbackfilled, manual, c.state().token(), c.version(), msViews, c.createdBy(), c.createdAt(),
                c.updatedBy(), c.updatedAt());
    }

    private static WaiverItemView waiverView(TestWaiverRepository.Waiver w, Map<String, String> milestoneNames,
            String caseId, String caseTitle, @Nullable String testRef, @Nullable String operationKey) {
        return new WaiverItemView(w.id(), w.projectId(), w.milestoneId(),
                milestoneNames.getOrDefault(w.milestoneId(), w.milestoneId()), caseId, caseTitle, testRef,
                w.kind().name(), w.state().name(), w.reason(), w.requestedBy(), w.requestedAt(), w.decidedBy(),
                w.decidedAt(), w.decideReason(), w.version(), w.state() == TestWaiverState.REQUESTED, operationKey);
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

    private static @Nullable String cleanQuery(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        if (value.length() > MAX_QUERY_LEN) {
            throw ValidationException.invalid("q", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_QUERY_LEN));
        }
        return value;
    }

    private static @Nullable String cleanOptional(@Nullable String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    private static @Nullable String parseKindFilter(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return TestCaseText.requiredKindCode(raw, "kind");
    }

    private static @Nullable TestCaseState parseCaseState(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return TestCaseState.parse("state", raw);
    }

    private static @Nullable TestCasePriority parsePriority(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("priority", raw, TestCasePriority.values());
    }

    private static @Nullable TestWaiverState parseWaiverState(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("waiverState", raw, TestWaiverState.values());
    }

    private static @Nullable TestRunState parseRunState(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("state", raw, TestRunState.values());
    }

    private static @Nullable TestRunSource parseRunSource(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("source", raw, TestRunSource.values());
    }

    private static @Nullable TestOutcome parseOutcome(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Tokens.parse("outcome", raw, TestOutcome.values());
    }

    private static Instant parseCursorInstant(@Nullable String raw) {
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
