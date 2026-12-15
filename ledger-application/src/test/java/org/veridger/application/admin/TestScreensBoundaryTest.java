// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.admin.TestScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.PlanDecisionForm;
import org.veridger.application.admin.TestScreens.PlanListRequest;
import org.veridger.application.admin.TestScreens.PlanSummaryView;
import org.veridger.application.admin.TestScreens.PlansView;
import org.veridger.application.admin.TestScreens.RunDetailRequest;
import org.veridger.application.admin.TestScreens.RunItemView;
import org.veridger.application.admin.TestScreens.RunListRequest;
import org.veridger.application.admin.TestScreens.WaiverDecisionForm;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.TestStandings.UnmetCase;
import org.veridger.application.write.ConsoleTestCaseOperation;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPlanChange;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.PageCursor;

class TestScreensBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("admin");

    private record Harness(TestScreens screens, ChoiceLists choices, MilestoneService milestones,
            MilestoneRepository milestoneRepo, ProjectAttributeService attributes, TestPlanRepository plans,
            TestRunRepository runs, TestScopeRepository scopes, TestWaiverRepository waivers,
            TestIngestRepository ingests, TestStandings standings, Cursors cursors, PageSessions pageSessions,
            ConsoleTestService consoleTests) {
    }

    private static Harness harness() {
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestPlanRepository plans = mock(TestPlanRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestStandings standings = mock(TestStandings.class);
        Cursors cursors = new Cursors();
        PageSessions pageSessions = mock(PageSessions.class);
        ConsoleTestService consoleTests = mock(ConsoleTestService.class);
        when(pageSessions.of(any())).thenReturn(List.of());
        when(choices.projectName(anyString())).thenReturn("Project Alpha");
        ProjectAttrDef testCasesDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, NOW);
        ProjectAttrDef ciGateDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CI_GATE, "CI", "CI",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "N", null, 2, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, NOW);
        when(attributes.of(anyString())).thenReturn(new ProjectAttributes("P1", List.of(testCasesDef, ciGateDef),
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"))));
        TestScreens screens = new TestScreens(choices, milestones, milestoneRepo, attributes, plans, runs, scopes,
                waivers, ingests, standings, cursors, pageSessions, consoleTests);
        return new Harness(screens, choices, milestones, milestoneRepo, attributes, plans, runs, scopes, waivers,
                ingests, standings, cursors, pageSessions, consoleTests);
    }

    private static ProjectView enabledProject(String id) {
        return new ProjectView(id, "ACME", "Acme", "Acme", true, 1L, true, Map.of(), true, true);
    }

    private static ProjectView disabledProject(String id) {
        return new ProjectView(id, "DIS", "Dis", "Dis", true, 1L, true, Map.of(), false, false);
    }

    @Test
    void casesSelectProjectValidationAndCaseDetailPaginationCoverAllBranches() {
        Harness h = harness();

        // selectProject(null) with no projects -> empty disabled list; with disabled-only -> fallback; with enabled -> picks first enabled.
        when(h.choices.projects()).thenReturn(List.of());
        assertThat(h.screens.cases(new CaseListRequest(null, null, null, null, 10, null)).testsEnabled()).isFalse();
        assertThat(h.screens.plans(new PlanListRequest(null, null, null, null, 10, null, null)).testsEnabled()).isFalse();
        assertThat(h.screens.runs(new RunListRequest(null, null, null, null, 10, null)).testsEnabled()).isFalse();
        assertThat(h.screens.newCaseForm(null).attributes().get("testsEnabled")).isEqualTo(false);

        when(h.choices.projects()).thenReturn(List.of(disabledProject("P_DIS")));
        assertThat(h.screens.cases(new CaseListRequest(null, null, null, null, 10, null)).testsEnabled()).isFalse();

        when(h.choices.projects()).thenReturn(List.of(disabledProject("P_DIS"), enabledProject("P1")));
        when(h.plans.frameworks("P1")).thenReturn(List.of("junit5"));
        // Query too long (> 200) and invalid case state throw ValidationException.
        assertThatThrownBy(() -> h.screens.cases(new CaseListRequest(null, "a".repeat(201), null, null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));
        assertThatThrownBy(() -> h.screens.cases(new CaseListRequest(null, null, "BOGUS", null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        // Valid state, oversized framework clipped to 32, truncated page produces nextCursor.
        TestPlanRepository.Case c1 = new TestPlanRepository.Case("ACME-TC-000001", "P1", 1, "pkg.A.t1()", "h1",
                "junit5", "T1", "src/A.java", "", ConsoleTestCaseOperation.MANUAL_FIRST_REV, TestCaseState.ACTIVE,
                "author", NOW);
        TestPlanRepository.Case c2 = new TestPlanRepository.Case("ACME-TC-000002", "P1", 2, "pkg.A.t2()", "h2",
                "junit5", "T2", "src/A.java", "smoke,fast", "ACME-TP-0001", TestCaseState.RETIRED, "author", NOW);
        when(h.plans.casePage(eq("P1"), eq("pkg"), eq(TestCaseState.RETIRED), eq("f".repeat(32)), eq(0L), eq(2)))
                .thenReturn(List.of(c1, c2));
        var listView = h.screens.cases(new CaseListRequest(null, " pkg ", "retired", "f".repeat(40), 1, null));
        assertThat(listView.page().truncated()).isTrue();
        assertThat(listView.page().nextCursor()).isNotNull();
        assertThat(listView.page().items().getFirst().manualOrigin()).isTrue();

        // caseDetail: null id rejected; detail with empty milestones, incoming/outgoing aliases, truncated results, null publishedAt.
        assertThatThrownBy(() -> h.screens.caseDetail(null, 10, null)).isInstanceOf(ValidationException.class);
        when(h.plans.findCase("ACME-TC-000002")).thenReturn(Optional.of(c2));
        when(h.plans.aliasesByCase("P1", "ACME-TC-000002")).thenReturn(List.of(
                new TestPlanRepository.CaseAlias("ACME-TC-000001", "ACME-TC-000002", "ACME-TP-0001"),
                new TestPlanRepository.CaseAlias("ACME-TC-000002", "ACME-TC-000003", "ACME-TP-0002")));
        when(h.plans.caseMilestones("P1", "ACME-TC-000002")).thenReturn(List.of());
        when(h.scopes.ownersOfCase("P1", "ACME-TC-000002", 50))
                .thenReturn(List.of(new TestScopeRepository.Owner("ISSUE", "ACME-I-0001")));
        when(h.waivers.ofCase("P1", "ACME-TC-000002", 50)).thenReturn(List.of());
        TestRunRepository.Run r1 = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "ACME-TP-0001", "rk1",
                "sha", "env", TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "author", NOW, null, 1L);
        TestRunRepository.Run r2 = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "ACME-TP-0001", "rk2",
                "sha", "env", TestRunSource.CI, null, null, null, 1, TestRunState.PUBLISHED, 2L, 1, 0, 0, 0, 0,
                "ci:1", NOW, NOW.plusSeconds(5), 1L);
        TestRunRepository.Result res = new TestRunRepository.Result("ACME-TC-000002", 1, TestOutcome.PASS, false, 1, 5L, null);
        when(h.runs.caseResultsPage("P1", "ACME-TC-000002", Long.MAX_VALUE, 2))
                .thenReturn(List.of(Map.entry(r1, res), Map.entry(r2, res)));
        when(h.milestoneRepo.names(any())).thenReturn(Map.of("M1", "v1"));
        PageModel detail = h.screens.caseDetail(" ACME-TC-000002 ", 1, null);
        assertThat(detail.attributes()).containsKeys("aliases", "resultsPage", "scopeOwners");

        // caseDetail with zero results & zero milestones skips milestoneRepo.names.
        when(h.runs.caseResultsPage("P1", "ACME-TC-000002", Long.MAX_VALUE, 11)).thenReturn(List.of());
        assertThat(h.screens.caseDetail("ACME-TC-000002", 10, null).attributes()).containsKey("testCase");

        // createCase registers failure callback which re-renders form with submitted values.
        when(h.milestones.list("P1", false)).thenReturn(List.of());
        when(h.consoleTests.addManualCase(eq(OWNER), any()))
                .thenReturn(new ConsoleTestCaseOperation.ManualCaseResult("ACME-TC-000003", "P1", null, null));
        AtomicReference<Supplier<PageModel>> failureRef = new AtomicReference<>();
        NewCaseForm form = new NewCaseForm("P1", "k", "junit5", "n", "p", "t", "");
        assertThat(h.screens.createCase(OWNER, form, failureRef::set)).isEqualTo("ACME-TC-000003");
        assertThat(failureRef.get().get().attributes().get("caseForm")).isEqualTo(form);
    }

    @Test
    void plansWaiversDecideWaiverAndCursorInstantValidationCoverAllBranches() {
        Harness h = harness();
        when(h.choices.projects()).thenReturn(List.of(enabledProject("P1")));
        when(h.milestones.list("P1", true)).thenReturn(List.of(
                new MilestoneService.Milestone("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));

        // Unknown milestoneId gets added to milestoneNames fallback, rev & waiver pages truncated, unmetPreview > 10.
        TestPlanRepository.Revision rev1 = new TestPlanRepository.Revision("ACME-TP-0001", "P1", "M_UNKNOWN", 1, null,
                "sha", "ref", 12, 12, 0, 0, 0, TestPlanState.HELD, "removed", "author", NOW);
        TestPlanRepository.Revision rev2 = new TestPlanRepository.Revision("ACME-TP-0002", "P1", "M_UNKNOWN", 2, "ACME-TP-0001",
                "sha", "ref", 12, 0, 0, 0, 0, TestPlanState.HELD, "removed", "author", NOW);
        when(h.plans.revisionsPage("P1", "M_UNKNOWN", TestPlanState.HELD, Long.MAX_VALUE, 2))
                .thenReturn(List.of(rev1, rev2));
        when(h.plans.heads("P1")).thenReturn(Map.of("M_UNKNOWN",
                new TestPlanRepository.Head("P1", "M_UNKNOWN", "ACME-TP-0001", 1, 2, 1)));
        when(h.plans.decisions(any())).thenReturn(Map.of());
        when(h.plans.pendingHeldCount("P1", "M_UNKNOWN")).thenReturn(2);
        when(h.runs.summary("P1", "M_UNKNOWN")).thenReturn(Optional.of(
                new TestRunRepository.Summary("P1", "M_UNKNOWN", "ACME-TP-0001", 12, 1, 11, 0, 0, 2)));
        List<UnmetCase> elevenUnmet = java.util.stream.IntStream.rangeClosed(1, 11)
                .mapToObj(i -> new UnmetCase("ACME-TC-00000" + i, "k" + i, "d" + i, TestStanding.FAIL)).toList();
        when(h.standings.unmetPreview("P1", "M_UNKNOWN", 11)).thenReturn(elevenUnmet);

        String wId1 = UUID.randomUUID().toString();
        String wId2 = UUID.randomUUID().toString();
        TestWaiverRepository.Waiver w1 = new TestWaiverRepository.Waiver(wId1, "P1", "M_UNKNOWN", "ACME-TC-000001",
                "ACME-TP-0001", TestWaiverKind.FLAKY, "flaky", TestWaiverState.REQUESTED, "author", NOW,
                null, null, null, 0L);
        TestWaiverRepository.Waiver w2 = new TestWaiverRepository.Waiver(wId2, "P1", "M_UNKNOWN", "ACME-TC-000002",
                "ACME-TP-0001", TestWaiverKind.FLAKY, "flaky", TestWaiverState.APPROVED, "author", NOW,
                "rev", NOW, "ok", 1L);
        when(h.waivers.waiverPage("P1", "M_UNKNOWN", TestWaiverState.REQUESTED, null, null, 2))
                .thenReturn(List.of(w1, w2));
        when(h.plans.cases(any())).thenReturn(Map.of());

        PlansView pv = h.screens.plans(new PlanListRequest("P1", "M_UNKNOWN", "HELD", "REQUESTED", 1, null, null));
        assertThat(pv.revisions().truncated()).isTrue();
        assertThat(pv.waivers().truncated()).isTrue();
        PlanSummaryView summary = (PlanSummaryView) pv.data().get("planSummary");
        assertThat(summary.hasMoreUnmet()).isTrue();
        assertThat(summary.unmetPreview()).hasSize(10);

        // Using the produced waiverCursor exercises parseCursorInstant valid path!
        when(h.waivers.waiverPage(eq("P1"), eq("M_UNKNOWN"), eq(TestWaiverState.REQUESTED), eq(NOW), eq(wId1), eq(2)))
                .thenReturn(List.of());
        PlansView pv2 = h.screens.plans(new PlanListRequest("P1", "M_UNKNOWN", "HELD", "REQUESTED", 1,
                pv.revisions().nextCursor(), pv.waivers().nextCursor()));
        assertThat(pv2.waivers().items()).isEmpty();

        // Malformed waiver cursor sortKey (empty & non-ISO) throws CURSOR_DAMAGED!
        // Compute a cursor whose filter matches by using the valid waiverCursor prefix and swapping the sortKey.
        PageCursor validCur = PageCursor.decode(pv.waivers().nextCursor(), PageCursor.Kind.TESTS);
        String prefix = validCur.sortKey().substring(0, validCur.sortKey().indexOf(':') + 1);
        String blankInstantCursor = new PageCursor(PageCursor.Kind.TESTS, prefix, wId1).encode();
        String badInstantCursor = new PageCursor(PageCursor.Kind.TESTS, prefix + "not-an-instant", wId1).encode();
        assertThatThrownBy(() -> h.screens.plans(new PlanListRequest("P1", "M_UNKNOWN", "HELD", "REQUESTED", 1,
                null, blankInstantCursor)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        assertThatThrownBy(() -> h.screens.plans(new PlanListRequest("P1", "M_UNKNOWN", "HELD", "REQUESTED", 1,
                null, badInstantCursor)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        // decideWaiver: waiver found vs missing/blank, returnMilestone found vs missing/blank, failure callback with opKey & blank opKey.
        when(h.waivers.find(wId1)).thenReturn(Optional.of(w1));
        when(h.milestoneRepo.findById("P1", "M1")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));
        when(h.milestoneRepo.findById("P1", "MISSING_M")).thenReturn(Optional.empty());
        when(h.consoleTests.decideWaiver(eq(OWNER), any(), any(), any(), any(), any()))
                .thenReturn(new TransitionResult(WriteStatus.COMMITTED, "test_waiver", wId1, "REQUESTED", "APPROVED",
                        1L, 10L, "owner", "owner", null, null));
        when(h.plans.revisionsPage(eq("P1"), any(), isNull(), eq(Long.MAX_VALUE), eq(51))).thenReturn(List.of());
        when(h.waivers.waiverPage(eq("P1"), any(), isNull(), isNull(), isNull(), eq(51))).thenReturn(List.of(w1, w2));

        AtomicReference<Supplier<PlansView>> waiverFail = new AtomicReference<>();
        WaiverDecisionForm wfWithKey = new WaiverDecisionForm(wId1, "APPROVED", 0L, "ok", "op-123", "P1", "M1");
        assertThat(h.screens.decideWaiver(OWNER, wfWithKey, waiverFail::set).milestoneId()).isEqualTo("M1");
        PlansView reRendered = waiverFail.get().get();
        assertThat(reRendered.data()).containsEntry("failedWaiverId", wId1);
        assertThat(reRendered.waivers().items().getFirst().operationKey()).isEqualTo("op-123");

        // Fallback when waiverId is blank/missing, returnMilestoneId is not found, and opKey is blank.
        when(h.waivers.find("missing-w")).thenReturn(Optional.empty());
        WaiverDecisionForm wfMissing = new WaiverDecisionForm("missing-w", "REJECTED", 0L, "no", "   ", "P1", "MISSING_M");
        assertThat(h.screens.decideWaiver(OWNER, wfMissing, waiverFail::set).milestoneId()).isNull();
        assertThat(waiverFail.get().get().waivers().items().getFirst().operationKey()).isNotBlank();

        WaiverDecisionForm wfBlankId = new WaiverDecisionForm("   ", "REJECTED", 0L, "no", null, "P1", "   ");
        assertThat(h.screens.decideWaiver(OWNER, wfBlankId, waiverFail::set).milestoneId()).isNull();
    }

    @Test
    void revisionDecidePlanRunsAndRunDetailCoverPaginationFallbacksAndNullGuards() {
        Harness h = harness();
        when(h.choices.projects()).thenReturn(List.of(enabledProject("P1")));

        // revision: null id rejected; valid revision with truncated diffs, missing catalog case, empty head/decision vs present.
        assertThatThrownBy(() -> h.screens.revision(null, 10, null)).isInstanceOf(ValidationException.class);
        TestPlanRepository.Revision rev = new TestPlanRepository.Revision("ACME-TP-0002", "P1", "M1", 2, null,
                "sha", "ref", 2, 2, 0, 0, 0, TestPlanState.HELD, "removed", "author", NOW);
        when(h.plans.revision("ACME-TP-0002")).thenReturn(Optional.of(rev));
        when(h.plans.head("P1", "M1")).thenReturn(Optional.empty());
        when(h.plans.decision("ACME-TP-0002")).thenReturn(Optional.empty());
        when(h.milestoneRepo.names(List.of("M1"))).thenReturn(Map.of("M1", "1.0"));
        when(h.plans.diffs("ACME-TP-0002", "", 2)).thenReturn(List.of(
                new TestPlanRepository.Diff("ACME-TC-000001", TestPlanChange.ADDED),
                new TestPlanRepository.Diff("ACME-TC-000002", TestPlanChange.REMOVED)));
        when(h.plans.cases(List.of("ACME-TC-000001"))).thenReturn(Map.of());
        PageModel revPage = h.screens.revision(" ACME-TP-0002 ", 1, null);
        assertThat(revPage.attributes()).containsKeys("revision", "diffsPage");

        // decidePlan failure callback with explicit operationKey and with null operationKey.
        when(h.consoleTests.decidePlan(eq(OWNER), any(), any(), any(), any(), any()))
                .thenReturn(new TransitionResult(WriteStatus.COMMITTED, "test_plan", "ACME-TP-0002", "HELD",
                        "PUBLISHED", 1L, 11L, "owner", "owner", null, null));
        when(h.plans.diffs("ACME-TP-0002", "", 51)).thenReturn(List.of());
        AtomicReference<Supplier<PageModel>> planFail = new AtomicReference<>();
        h.screens.decidePlan(OWNER, new PlanDecisionForm("ACME-TP-0002", "PUBLISHED", 0L, "ok", "op-plan"), planFail::set);
        assertThat(planFail.get().get().attributes().get("decisionOperationKey")).isEqualTo("op-plan");
        h.screens.decidePlan(OWNER, new PlanDecisionForm("ACME-TP-0002", "PUBLISHED", 0L, "ok", null), planFail::set);
        assertThat(planFail.get().get().attributes().get("decisionOperationKey")).isNotNull();

        // runs: unknown milestone fallback, truncated page, FAILED_IMPORT ingest error + CI gate exclusion.
        when(h.milestones.list("P1", true)).thenReturn(List.of());
        TestRunRepository.Run failRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M_X", 1, "ACME-TP-0001", "rk1",
                "sha", "env", TestRunSource.CI, "sub", "ref", "sha", 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                "ci:1", NOW, null, 0L);
        TestRunRepository.Run okRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M_X", 2, "ACME-TP-0001", "rk2",
                "sha", "env", TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "author", NOW, NOW, 1L);
        when(h.runs.runPage("P1", "M_X", TestRunState.FAILED_IMPORT, TestRunSource.CI, Long.MAX_VALUE, 2))
                .thenReturn(List.of(failRun, okRun));
        TestIngestRepository.Ingest errIngest = new TestIngestRepository.Ingest("ing-1", "P1", "M_X", "ACME-TR-0001",
                "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.FAILED, 3L, "BAD_XML", "ci:1", NOW, NOW);
        when(h.ingests.latestOfRuns(List.of("ACME-TR-0001"))).thenReturn(Map.of("ACME-TR-0001", errIngest));
        var runsView = h.screens.runs(new RunListRequest("P1", "M_X", "FAILED_IMPORT", "CI", 1, null));
        assertThat(runsView.page().truncated()).isTrue();
        assertThat(runsView.page().items().getFirst().ingestError()).isNotNull();
        assertThat(runsView.page().items().getFirst().ciGateExcluded()).isTrue();

        // runDetail: null id rejected; valid run with truncated results and missing catalog case fallback.
        assertThatThrownBy(() -> h.screens.runDetail(new RunDetailRequest(null, false, null, null, 10, null)))
                .isInstanceOf(ValidationException.class);
        when(h.runs.run("ACME-TR-0002")).thenReturn(Optional.of(okRun));
        when(h.ingests.ofRun("ACME-TR-0002")).thenReturn(Optional.empty());
        when(h.runs.shardsOf("ACME-TR-0002")).thenReturn(List.of(new TestRunRepository.Shard(1, "sha", 2)));
        when(h.runs.resultPage("ACME-TR-0002", "", true, TestOutcome.FAIL, "q", 2)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-000001", 1, TestOutcome.FAIL, false, 1, 5L, "bad"),
                new TestRunRepository.Result("ACME-TC-000002", 1, TestOutcome.FAIL, false, 1, 5L, "bad2")));
        when(h.plans.cases(List.of("ACME-TC-000001"))).thenReturn(Map.of());
        PageModel runDetail = h.screens.runDetail(new RunDetailRequest(" ACME-TR-0002 ", true, "FAIL", "q", 1, null));
        assertThat(runDetail.attributes()).containsKeys("run", "shards", "resultsPage");
    }

    @Test
    void untruncatedViewsDecisionsNavStatesAndBlankFiltersCoverRemainingBranches() {
        Harness h = harness();
        ProjectView p1 = enabledProject("P1");
        ProjectView pDis = disabledProject("P_DIS");
        when(h.choices.projects()).thenReturn(List.of(p1, pDis));
        when(h.plans.frameworks("P1")).thenReturn(List.of("junit5"));
        when(h.milestones.list("P1", true)).thenReturn(List.of(
                new MilestoneService.Milestone("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));

        // cases() with explicit blank-padded project, blank state/q/framework, untruncated slice with null tags.
        TestPlanRepository.Case nullTagCase = new TestPlanRepository.Case("ACME-TC-000010", "P1", 10, "pkg.B.t1()", "h",
                "junit5", "T10", null, null, "ACME-TP-0001", TestCaseState.ACTIVE, "author", NOW);
        when(h.plans.casePage("P1", null, null, null, 0L, 11)).thenReturn(List.of(nullTagCase));
        var untruncCases = h.screens.cases(new CaseListRequest("  P1  ", "   ", "   ", "   ", 10, null));
        assertThat(untruncCases.page().truncated()).isFalse();
        assertThat(untruncCases.page().items().getFirst().tags()).isEmpty();

        // caseDetail() with populated caseMilestones, untruncated results, and testsDisabled project.
        when(h.attributes.of("P_DIS")).thenReturn(new ProjectAttributes("P_DIS", List.of(), List.of()));
        TestPlanRepository.Case disCase = new TestPlanRepository.Case("ACME-TC-000011", "P_DIS", 11, "pkg.C.t1()", "h",
                "junit5", "T11", null, null, "ACME-TP-0001", TestCaseState.ACTIVE, "author", NOW);
        when(h.plans.findCase("ACME-TC-000011")).thenReturn(Optional.of(disCase));
        when(h.plans.aliasesByCase("P_DIS", "ACME-TC-000011")).thenReturn(List.of());
        when(h.plans.caseMilestones("P_DIS", "ACME-TC-000011")).thenReturn(List.of(
                new TestPlanRepository.CaseMilestone("M1", "ACME-TP-0001", false)));
        when(h.scopes.ownersOfCase("P_DIS", "ACME-TC-000011", 50)).thenReturn(List.of());
        when(h.waivers.ofCase("P_DIS", "ACME-TC-000011", 50)).thenReturn(List.of());
        when(h.runs.caseResultsPage("P_DIS", "ACME-TC-000011", Long.MAX_VALUE, 11)).thenReturn(List.of());
        when(h.milestoneRepo.names(any())).thenReturn(Map.of("M1", "1.0"));
        PageModel disDetail = h.screens.caseDetail("ACME-TC-000011", 10, null);
        assertThat(disDetail.attributes().get("testsDisabledNotice")).isEqualTo(true);

        // plans() with blank revState/waiverState/milestoneId, head=null & headRevId=null summaries,
        // RevisionItemView with Decision present, isHead=true, publishable=true/false combinations, and small unmetPreview.
        TestPlanRepository.Revision rHead = new TestPlanRepository.Revision("ACME-TP-0001", "P1", "M1", 1, null,
                "sha", "ref", 5, 5, 0, 0, 0, TestPlanState.PUBLISHED, null, "author", NOW);
        TestPlanRepository.Revision rDecided = new TestPlanRepository.Revision("ACME-TP-0002", "P1", "M1", 2, "ACME-TP-0001",
                "sha", "ref", 5, 0, 0, 0, 0, TestPlanState.HELD, "removed", "author", NOW);
        TestPlanRepository.Revision rPublishable = new TestPlanRepository.Revision("ACME-TP-0003", "P1", "M1", 3,
                "ACME-TP-0001", "sha", "ref", 5, 0, 0, 0, 0, TestPlanState.HELD, "removed", "author", NOW);
        TestPlanRepository.Revision rNoHeadRoot = new TestPlanRepository.Revision("ACME-TP-0004", "P1", "M2", 1, null,
                "sha", "ref", 1, 1, 0, 0, 0, TestPlanState.HELD, "held", "author", NOW);
        TestPlanRepository.Revision rNoHeadNonRoot = new TestPlanRepository.Revision("ACME-TP-0005", "P1", "M2", 2,
                "ACME-TP-0004", "sha", "ref", 1, 0, 0, 0, 0, TestPlanState.HELD, "held", "author", NOW);
        when(h.plans.revisionsPage("P1", null, null, Long.MAX_VALUE, 11))
                .thenReturn(List.of(rHead, rDecided, rPublishable, rNoHeadRoot, rNoHeadNonRoot));
        when(h.plans.heads("P1")).thenReturn(Map.of("M1", new TestPlanRepository.Head("P1", "M1", "ACME-TP-0001", 1, 1, 2)));
        when(h.plans.decisions(any())).thenReturn(Map.of("ACME-TP-0002",
                new TestPlanRepository.Decision("ACME-TP-0002", TestPlanState.ABANDONED, "drop", "rev", NOW)));
        when(h.waivers.waiverPage("P1", null, null, null, null, 11)).thenReturn(List.of());
        PlansView allPlans = h.screens.plans(new PlanListRequest("P1", "   ", "   ", "   ", 10, null, null));
        assertThat(allPlans.revisions().truncated()).isFalse();
        assertThat(allPlans.revisions().items().get(0).head()).isTrue();
        assertThat(allPlans.revisions().items().get(1).decision()).isNotNull();
        assertThat(allPlans.revisions().items().get(2).publishable()).isTrue();
        assertThat(allPlans.revisions().items().get(3).publishable()).isTrue();
        assertThat(allPlans.revisions().items().get(4).publishable()).isFalse();

        // plans() for milestone M1 with <= 10 unmet cases (hasMoreUnmet=false) and M_EMPTY with null headRevId.
        when(h.plans.pendingHeldCount("P1", "M1")).thenReturn(1);
        when(h.runs.summary("P1", "M1")).thenReturn(Optional.empty());
        when(h.standings.unmetPreview("P1", "M1", 11)).thenReturn(List.of());
        when(h.plans.revisionsPage("P1", "M1", null, Long.MAX_VALUE, 11)).thenReturn(List.of());
        when(h.waivers.waiverPage("P1", "M1", null, null, null, 11)).thenReturn(List.of());
        PlansView m1Plans = h.screens.plans(new PlanListRequest("P1", "M1", null, null, 10, null, null));
        assertThat(((PlanSummaryView) m1Plans.data().get("planSummary")).hasMoreUnmet()).isFalse();

        when(h.plans.heads("P1")).thenReturn(Map.of("M1", new TestPlanRepository.Head("P1", "M1", null, 0, 0, 0)));
        PlansView emptyHeadPlans = h.screens.plans(new PlanListRequest("P1", "M1", null, null, 10, null, null));
        assertThat(((PlanSummaryView) emptyHeadPlans.data().get("planSummary")).hasPlan()).isFalse();

        // revision() with present head, present decision, untruncated diffs, and catalog case found.
        when(h.plans.revision("ACME-TP-0002")).thenReturn(Optional.of(rDecided));
        when(h.plans.head("P1", "M1")).thenReturn(Optional.of(new TestPlanRepository.Head("P1", "M1", "ACME-TP-0001", 1, 1, 2)));
        when(h.plans.decision("ACME-TP-0002")).thenReturn(Optional.of(
                new TestPlanRepository.Decision("ACME-TP-0002", TestPlanState.ABANDONED, "drop", "rev", NOW)));
        when(h.plans.diffs("ACME-TP-0002", "", 11))
                .thenReturn(List.of(new TestPlanRepository.Diff("ACME-TC-000010", TestPlanChange.ADDED)));
        when(h.plans.cases(List.of("ACME-TC-000010"))).thenReturn(Map.of("ACME-TC-000010", nullTagCase));
        PageModel revFound = h.screens.revision("ACME-TP-0002", 10, null);
        assertThat(revFound.attributes()).containsKey("revision");

        // runs() with blank filters, untruncated list with zero FAILED_IMPORT runs, and ciGate=ON (not excluded).
        ProjectAttrDef ciGateDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CI_GATE, "CI", "CI", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(h.attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(ciGateDef),
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y"))));
        TestRunRepository.Run ciOkRun = new TestRunRepository.Run("ACME-TR-0010", "P1", "M1", 10, "ACME-TP-0001", "rk10",
                "sha", "env", TestRunSource.CI, "s", "r", "c", 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "ci:1", NOW, NOW, 1L);
        when(h.runs.runPage("P1", null, null, null, Long.MAX_VALUE, 11)).thenReturn(List.of(ciOkRun));
        var untruncRuns = h.screens.runs(new RunListRequest("P1", "   ", "   ", "   ", 10, null));
        assertThat(untruncRuns.page().truncated()).isFalse();
        assertThat(untruncRuns.page().items().getFirst().ciGateExcluded()).isFalse();

        // runDetail() with blank outcome/q, present ingest (no errorText and with errorText), empty results & populated catalog case.
        when(h.runs.run("ACME-TR-0010")).thenReturn(Optional.of(ciOkRun));
        when(h.ingests.ofRun("ACME-TR-0010")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-ok", "P1", "M1",
                "ACME-TR-0010", "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.PARSED, null, null,
                "ci:1", NOW, NOW)));
        when(h.runs.shardsOf("ACME-TR-0010")).thenReturn(List.of());
        when(h.runs.resultPage("ACME-TR-0010", "", false, null, null, 11)).thenReturn(List.of());
        PageModel emptyRd = h.screens.runDetail(new RunDetailRequest("ACME-TR-0010", false, "   ", "   ", 10, null));
        assertThat(((RunItemView) emptyRd.attributes().get("run")).ingestError()).isNull();

        when(h.ingests.ofRun("ACME-TR-0010")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-warn", "P1", "M1",
                "ACME-TR-0010", "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.FAILED, 1L, "warn",
                "ci:1", NOW, NOW)));
        when(h.runs.resultPage("ACME-TR-0010", "", false, null, null, 11)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-000010", 1, TestOutcome.PASS, false, 1, 5L, null)));
        when(h.plans.cases(List.of("ACME-TC-000010"))).thenReturn(Map.of("ACME-TC-000010", nullTagCase));
        PageModel popRd = h.screens.runDetail(new RunDetailRequest("ACME-TR-0010", false, null, null, 10, null));
        assertThat(((RunItemView) popRd.attributes().get("run")).ingestError()).isNotNull();
    }

    @Test
    void selectProjectHonorsActiveDefaultProjectOverAlphabeticalOrder() {
        Harness h = harness();
        ProjectView aProj = new ProjectView("A_PROJ", "AP", "Alpha", "Alpha", true, 1L, true, Map.of(), true, true,
                0L, null, null, false);
        ProjectView zProjDefault = new ProjectView("Z_PROJ", "ZP", "Zeta", "Zeta", true, 1L, true, Map.of(), true, true,
                0L, null, null, true);
        when(h.choices.projects()).thenReturn(List.of(aProj, zProjDefault));
        when(h.plans.frameworks("Z_PROJ")).thenReturn(List.of());
        when(h.plans.casePage(eq("Z_PROJ"), any(), any(), any(), anyLong(), eq(11))).thenReturn(List.of());

        var result = h.screens.cases(new CaseListRequest(null, null, null, null, 10, null));
        assertThat(result.choice().selected()).isEqualTo("Z_PROJ");
        assertThat(result.choice().projects()).extracting(ProjectView::id).containsExactly("Z_PROJ", "A_PROJ");

        // When the default project has tests disabled, select the first active tests-enabled project while keeping default first in dropdown
        ProjectView zDisabledDefault = new ProjectView("Z_PROJ", "ZP", "Zeta", "Zeta", true, 1L, true, Map.of(), false,
                false, 0L, null, null, true);
        when(h.choices.projects()).thenReturn(List.of(aProj, zDisabledDefault));
        when(h.plans.frameworks("A_PROJ")).thenReturn(List.of());
        when(h.plans.casePage(eq("A_PROJ"), any(), any(), any(), anyLong(), eq(11))).thenReturn(List.of());

        var fallback = h.screens.cases(new CaseListRequest(null, null, null, null, 10, null));
        assertThat(fallback.choice().selected()).isEqualTo("A_PROJ");
        assertThat(fallback.choice().projects()).extracting(ProjectView::id).containsExactly("Z_PROJ", "A_PROJ");
    }
}
