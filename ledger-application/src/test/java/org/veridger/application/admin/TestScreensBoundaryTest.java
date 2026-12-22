// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.TestScreens.CaseDetailResult;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.admin.TestScreens.EditCaseForm;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestScreens.MilestoneSummaryView;
import org.veridger.application.admin.TestScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.RunDetailRequest;
import org.veridger.application.admin.TestScreens.RunItemView;
import org.veridger.application.admin.TestScreens.RunListRequest;
import org.veridger.application.admin.TestScreens.UnmetCaseView;
import org.veridger.application.admin.TestScreens.WaiverDecisionForm;
import org.veridger.application.admin.TestScreens.WaiverItemView;
import org.veridger.application.admin.TestScreens.WaiversListRequest;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.TestStandings.UnmetCase;
import org.veridger.application.write.ConsoleTestCaseOperation.BulkLinkResult;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.application.write.WriteStatus;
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
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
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
            MilestoneRepository milestoneRepo, ProjectAttributeService attributes, TestCaseRepository cases,
            TestRunRepository runs, TestScopeRepository scopes, TestWaiverRepository waivers,
            TestIngestRepository ingests, TestStandings standings, Cursors cursors, PageSessions pageSessions,
            ConsoleTestService consoleTests) {
    }

    private static Harness harness() {
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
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
        when(choices.codes(CodeGroup.TEST_CASE_KIND)).thenReturn(List.of());
        when(milestones.list(anyString(), eq(true))).thenReturn(List.of());
        when(milestones.list(anyString(), eq(false))).thenReturn(List.of());
        ProjectAttrDef testCasesDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, NOW);
        ProjectAttrDef ciGateDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CI_GATE, "CI", "CI",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "N", null, 2, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, NOW);
        when(attributes.of(anyString())).thenReturn(new ProjectAttributes("P1", List.of(testCasesDef, ciGateDef),
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"))));
        TestScreens screens = new TestScreens(choices, milestones, milestoneRepo, attributes, cases, runs, scopes,
                waivers, ingests, standings, cursors, pageSessions, consoleTests);
        return new Harness(screens, choices, milestones, milestoneRepo, attributes, cases, runs, scopes, waivers,
                ingests, standings, cursors, pageSessions, consoleTests);
    }

    private static ProjectView enabledProject() {
        return new ProjectView("P1", "ACME", "Acme", "Acme", true, 1L, true, Map.of(), true, true);
    }

    private static ProjectView disabledProject() {
        return new ProjectView("P_DIS", "DIS", "Dis", "Dis", true, 1L, true, Map.of(), false, false);
    }

    private static TestCaseRepository.Case tc(String id, String project, String kind, long no, String title,
            @Nullable String testRef, @Nullable String tags, @Nullable String priorId, TestCaseState state) {
        return new TestCaseRepository.Case(id, project, kind, no, no, title, "Purpose of " + title, null, null, null,
                TestCasePriority.P2, testRef, testRef == null ? null : "h" + no,
                testRef == null ? "title:" + no : testRef, "junit5", "src/A.java", tags, priorId, state, 1L,
                "author", NOW, "author", NOW);
    }

    @Test
    void casesSelectProjectValidationCaseDetailRedirectAndMutationsCoverAllBranches() {
        Harness h = harness();

        // selectProject(null) with no projects -> empty disabled list; with disabled-only -> fallback; with enabled -> picks first enabled.
        when(h.choices.projects()).thenReturn(List.of());
        assertThat(h.screens.cases(new CaseListRequest(null, null, null, null, null, null, null, 10, null))
                .testsEnabled()).isFalse();
        assertThat(h.screens.waivers(new WaiversListRequest(null, null, null, 10, null)).testsEnabled()).isFalse();
        assertThat(h.screens.runs(new RunListRequest(null, null, null, null, 10, null)).testsEnabled()).isFalse();
        assertThat(h.screens.newCaseForm(null).attributes().get("testsEnabled")).isEqualTo(false);

        when(h.choices.projects()).thenReturn(List.of(disabledProject()));
        assertThat(h.screens.cases(new CaseListRequest(null, null, null, null, null, null, null, 10, null))
                .testsEnabled()).isFalse();

        when(h.choices.projects()).thenReturn(List.of(disabledProject(), enabledProject()));
        when(h.cases.frameworks("P1")).thenReturn(List.of("junit5"));
        // Query too long (> 200), invalid case state, and invalid priority throw ValidationException.
        assertThatThrownBy(() -> h.screens.cases(
                new CaseListRequest(null, null, null, null, null, null, "a".repeat(201), 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));
        assertThatThrownBy(() -> h.screens.cases(
                new CaseListRequest(null, null, null, "BOGUS", null, null, null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> h.screens.cases(
                new CaseListRequest(null, null, null, null, "P9", null, null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        assertThatThrownBy(() -> h.screens.cases(
                new CaseListRequest(null, null, "unit", null, null, null, null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT));

        // Valid state/priority/kind, oversized framework clipped to 32, truncated page produces nextCursor.
        TestCaseRepository.Case c1 = tc("ACME-TC-MANUAL-0001", "P1", "MANUAL", 1, "Manual T1", null, "", null,
                TestCaseState.ACTIVE);
        TestCaseRepository.Case c2 = tc("ACME-TC-UNIT-0002", "P1", "UNIT", 2, "Unit T2", "pkg.A.t2()", "smoke,fast",
                "ACME-TC-000002", TestCaseState.RETIRED);
        when(h.cases.casePage(eq("P1"), eq("M1"), eq("UNIT"), eq(TestCaseState.RETIRED), eq(TestCasePriority.P2),
                eq("f".repeat(32)), eq("pkg"), eq(0L), eq(2))).thenReturn(List.of(c1, c2));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-MANUAL-0001"))).thenReturn(Map.of(
                "ACME-TC-MANUAL-0001", List.of(new TestCaseRepository.CaseMilestone("M1", false, 0L, "author", NOW))));
        var listView = h.screens.cases(new CaseListRequest(null, "M1", "UNIT", "retired", "P2", "f".repeat(40),
                " pkg ", 1, null));
        assertThat(listView.page().truncated()).isTrue();
        assertThat(listView.page().nextCursor()).isNotNull();
        assertThat(listView.page().items().getFirst().manualCase()).isTrue();

        // Cursor encoded for q="pkg" must be rejected when reused with a different search query q="other"
        String cursorForPkg = listView.page().nextCursor();
        assertThatThrownBy(() -> h.screens.cases(new CaseListRequest(null, "M1", "UNIT", "retired", "P2",
                "f".repeat(40), "other", 1, cursorForPkg)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.CURSOR_OTHER_FILTERS));

        // caseDetail: null id rejected; pre-v17 prior_id redirects 302 when found and throws NOT_FOUND when absent.
        assertThatThrownBy(() -> h.screens.caseDetail(null, 10, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("case_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_ID_FORMAT);
                });
        when(h.cases.findByPriorId("ACME-TC-000002")).thenReturn(Optional.of(c2));
        CaseDetailResult redirected = h.screens.caseDetail(" ACME-TC-000002 ", 10, null);
        assertThat(redirected.page()).isNull();
        assertThat(redirected.redirectToId()).isEqualTo("ACME-TC-UNIT-0002");

        // Case-variant pre-v17 id does not match uppercase prior_id lookups.
        assertThatThrownBy(() -> h.screens.caseDetail("acme-TC-000002", 10, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("case_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_ID_FORMAT);
                });
        verify(h.cases, never()).findByPriorId("acme-TC-000002");

        // Un-renumbered pre-v17 row (id == prior_id) must render directly without a self-redirect loop
        TestCaseRepository.Case unmigrated = tc("ACME-TC-000003", "P1", "UNIT", 3, "Pending backfill", "pkg.A.t3()",
                "", "ACME-TC-000003", TestCaseState.ACTIVE);
        when(h.cases.findByPriorId("ACME-TC-000003")).thenReturn(Optional.of(unmigrated));
        when(h.cases.findCase("ACME-TC-000003")).thenReturn(Optional.of(unmigrated));
        when(h.cases.caseMilestones("P1", "ACME-TC-000003")).thenReturn(List.of());
        when(h.cases.aliasesByCase("P1", "ACME-TC-000003")).thenReturn(List.of());
        when(h.scopes.ownersOfCase("P1", "ACME-TC-000003", 50)).thenReturn(List.of());
        when(h.waivers.ofCase("P1", "ACME-TC-000003", 50)).thenReturn(List.of());
        when(h.runs.caseResultsPage("P1", "ACME-TC-000003", Long.MAX_VALUE, 11)).thenReturn(List.of());
        CaseDetailResult direct = h.screens.caseDetail("ACME-TC-000003", 10, null);
        assertThat(direct.redirectToId()).isNull();
        assertThat(direct.page()).isNotNull();
        assertThat(direct.page().attributes()).containsEntry("caseUnbackfilled", true);
        assertThat(((TestScreens.CaseItemView) Objects.requireNonNull(direct.page().attributes().get("testCase")))
                .unbackfilled()).isTrue();

        // Mixed partial backfill list marks only unbackfilled rows.
        when(h.cases.casePage(eq("P1"), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(0L), eq(11)))
                .thenReturn(List.of(c2, unmigrated));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-UNIT-0002", "ACME-TC-000003"))).thenReturn(Map.of());
        var mixed = h.screens.cases(new CaseListRequest("P1", null, null, null, null, null, null, 10, null));
        assertThat(mixed.page().items()).extracting(TestScreens.CaseItemView::id,
                TestScreens.CaseItemView::unbackfilled)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ACME-TC-UNIT-0002", false),
                        org.assertj.core.groups.Tuple.tuple("ACME-TC-000003", true));

        // Mutations on unbackfilled rows fail explicitly with SCHEMA_PENDING without calling consoleTests.
        AtomicReference<@Nullable Supplier<PageModel>> unusedFailure = new AtomicReference<>();
        EditCaseForm unmigratedEdit = new EditCaseForm("P1", "ACME-TC-000003", 1L, "t", "p", null, null, null,
                null, null, null, null, null, "ACTIVE", "r", "op-unmig-1");
        assertThatThrownBy(() -> h.screens.editCase(OWNER, unmigratedEdit, unusedFailure::set))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_PENDING));
        assertThatThrownBy(() -> h.screens.changeCaseMilestone(OWNER, "ACME-TC-000003", "M1", false, "op-unmig-2",
                unusedFailure::set))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_PENDING));
        verify(h.consoleTests, never()).editCase(eq(OWNER), org.mockito.ArgumentMatchers.argThat(
                cmd -> "ACME-TC-000003".equals(cmd.id())));
        verify(h.consoleTests, never()).changeCaseMilestone(eq(OWNER), eq("ACME-TC-000003"), any(), any(Boolean.class),
                any());

        when(h.cases.findByPriorId("ACME-TC-000099")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> h.screens.caseDetail("ACME-TC-000099", 10, null))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        EditCaseForm missingPriorEdit = new EditCaseForm("P1", "ACME-TC-000099", 1L, "t", "p", null, null, null,
                null, null, null, null, null, "ACTIVE", "r", "op-miss-1");
        assertThatThrownBy(() -> h.screens.editCase(OWNER, missingPriorEdit, unusedFailure::set))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> h.screens.changeCaseMilestone(OWNER, "ACME-TC-000099", "M1", false, "op-miss-2",
                unusedFailure::set))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Canonical caseDetail: empty milestones, incoming/outgoing aliases, truncated results, null publishedAt.
        when(h.cases.findCase("ACME-TC-UNIT-0002")).thenReturn(Optional.of(c2));
        when(h.cases.aliasesByCase("P1", "ACME-TC-UNIT-0002")).thenReturn(List.of(
                new TestCaseRepository.CaseAlias("ACME-TC-UNIT-0001", "ACME-TC-UNIT-0002", "author", NOW),
                new TestCaseRepository.CaseAlias("ACME-TC-UNIT-0002", "ACME-TC-UNIT-0003", "author", NOW)));
        when(h.cases.caseMilestones("P1", "ACME-TC-UNIT-0002")).thenReturn(List.of());
        when(h.scopes.ownersOfCase("P1", "ACME-TC-UNIT-0002", 50))
                .thenReturn(List.of(new TestScopeRepository.Owner("ISSUE", "ACME-I-0001")));
        when(h.waivers.ofCase("P1", "ACME-TC-UNIT-0002", 50)).thenReturn(List.of());
        TestRunRepository.Run r1 = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk1",
                "sha", "env", TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "author", NOW, null, 1L);
        TestRunRepository.Run r2 = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "rk2",
                "sha", "env", TestRunSource.CI, null, null, null, 1, TestRunState.PUBLISHED, 2L, 1, 0, 0, 0, 0,
                "ci:1", NOW, NOW.plusSeconds(5), 1L);
        TestRunRepository.Result res = new TestRunRepository.Result("ACME-TC-UNIT-0002", 1, TestOutcome.PASS, false, 1,
                5L, null);
        when(h.runs.caseResultsPage("P1", "ACME-TC-UNIT-0002", Long.MAX_VALUE, 2))
                .thenReturn(List.of(Map.entry(r1, res), Map.entry(r2, res)));
        when(h.milestoneRepo.names(any())).thenReturn(Map.of("M1", "v1"));
        CaseDetailResult detailResult = h.screens.caseDetail(" ACME-TC-UNIT-0002 ", 1, null);
        assertThat(detailResult.redirectToId()).isNull();
        assertThat(Objects.requireNonNull(detailResult.page()).attributes())
                .containsKeys("aliases", "resultsPage", "scopeOwners", "editForm");

        // caseDetail with zero results & zero milestones skips milestoneRepo.names.
        when(h.runs.caseResultsPage("P1", "ACME-TC-UNIT-0002", Long.MAX_VALUE, 11)).thenReturn(List.of());
        assertThat(Objects.requireNonNull(h.screens.caseDetail("ACME-TC-UNIT-0002", 10, null).page()).attributes())
                .containsKey("testCase");

        // createCase, editCase, and changeCaseMilestone register failure callbacks and pass exact title/purpose to ConsoleTestService.
        when(h.consoleTests.createCase(eq(OWNER), any()))
                .thenReturn(new TestCaseSaveResult(WriteStatus.COMMITTED, "P1", "ACME-TC-MANUAL-0003", "MANUAL", "Title",
                        "ACTIVE", 1L, List.of("M1"), 10L, "owner", "owner"));
        AtomicReference<@Nullable Supplier<PageModel>> failureRef = new AtomicReference<>();
        NewCaseForm form = new NewCaseForm("P1", "MANUAL", "Title", "Purpose", null, null, null, "P2", null, null,
                null, "smoke", List.of("M1"), "op-create-1");
        assertThat(h.screens.createCase(OWNER, form, failureRef::set)).isEqualTo("ACME-TC-MANUAL-0003");
        org.mockito.ArgumentCaptor<org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand> createCaptor =
                org.mockito.ArgumentCaptor.forClass(org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand.class);
        verify(h.consoleTests).createCase(eq(OWNER), createCaptor.capture());
        assertThat(createCaptor.getValue().title()).isEqualTo("Title");
        assertThat(createCaptor.getValue().purpose()).isEqualTo("Purpose");
        assertThat(createCaptor.getValue().operationKey()).isEqualTo("op-create-1");
        assertThat(Objects.requireNonNull(failureRef.get()).get().attributes().get("caseForm")).isEqualTo(form);

        when(h.consoleTests.editCase(eq(OWNER), any()))
                .thenReturn(new TestCaseSaveResult(WriteStatus.COMMITTED, "P1", "ACME-TC-UNIT-0002", "UNIT", "Updated",
                        "ACTIVE", 2L, List.of(), 11L, "owner", "owner"));
        when(h.runs.caseResultsPage("P1", "ACME-TC-UNIT-0002", Long.MAX_VALUE, 51)).thenReturn(List.of());
        EditCaseForm editForm = new EditCaseForm("P1", "ACME-TC-UNIT-0002", 1L, "Updated", "New purpose", null, null,
                null, "P1", "pkg.A.t2()", "junit5", "src/A.java", "smoke", "ACTIVE", "clarify", "op-edit-1");
        assertThat(h.screens.editCase(OWNER, editForm, failureRef::set)).isEqualTo("ACME-TC-UNIT-0002");
        org.mockito.ArgumentCaptor<org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand> editCaptor =
                org.mockito.ArgumentCaptor.forClass(org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand.class);
        verify(h.consoleTests).editCase(eq(OWNER), editCaptor.capture());
        assertThat(editCaptor.getValue().title()).isEqualTo("Updated");
        assertThat(editCaptor.getValue().purpose()).isEqualTo("New purpose");
        assertThat(editCaptor.getValue().operationKey()).isEqualTo("op-edit-1");
        assertThat(Objects.requireNonNull(failureRef.get()).get().attributes().get("editFormFailed")).isEqualTo(true);

        h.screens.changeCaseMilestone(OWNER, "ACME-TC-UNIT-0002", "M1", false, "op-link-1", failureRef::set);
        verify(h.consoleTests).changeCaseMilestone(OWNER, "ACME-TC-UNIT-0002", "M1", false, "op-link-1");
        assertThat(Objects.requireNonNull(failureRef.get()).get().attributes().get("editFormFailed")).isEqualTo(false);

        // Migrated pre-v17 prior_id resolves to the canonical v17 id for edits and milestone links.
        EditCaseForm priorEdit = new EditCaseForm("P1", "ACME-TC-000002", 1L, "Updated", "New purpose", null, null,
                null, "P1", "pkg.A.t2()", "junit5", "src/A.java", "smoke", "ACTIVE", "clarify", "op-edit-prior");
        assertThat(h.screens.editCase(OWNER, priorEdit, failureRef::set)).isEqualTo("ACME-TC-UNIT-0002");
        assertThat(h.screens.changeCaseMilestone(OWNER, "ACME-TC-000002", "M1", false, "op-link-prior",
                failureRef::set)).isEqualTo("ACME-TC-UNIT-0002");
        verify(h.consoleTests).changeCaseMilestone(OWNER, "ACME-TC-UNIT-0002", "M1", false, "op-link-prior");
    }

    @Test
    void waiversDecideWaiverBulkLinkCarryOverAndCursorInstantValidationCoverAllBranches() {
        Harness h = harness();
        when(h.choices.projects()).thenReturn(List.of(enabledProject()));
        when(h.milestones.list("P1", true)).thenReturn(List.of(
                new MilestoneService.Milestone("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));

        // Unknown milestoneId gets added to milestoneNames fallback, waiver page truncated, unmetPreview > 10.
        List<UnmetCase> tenUnmet = java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(i -> new UnmetCase(String.format("ACME-TC-UNIT-%04d", i), "UNIT", "Case " + i, "k" + i,
                        TestStanding.FAIL)).toList();
        // every count differs from every other, so a summary that mixes two of them up is told apart
        when(h.standings.milestoneCoverage(eq("P1"), anyString(), eq(10))).thenReturn(
                new TestStandings.MilestoneCoverage(true, 20, 1, 11, 3, 5, 19, tenUnmet, true));

        String wId1 = UUID.randomUUID().toString();
        String wId2 = UUID.randomUUID().toString();
        TestWaiverRepository.Waiver w1 = new TestWaiverRepository.Waiver(wId1, "P1", "M_UNKNOWN", "ACME-TC-UNIT-0001",
                TestWaiverKind.FLAKY, "flaky", TestWaiverState.REQUESTED, "author", NOW,
                null, null, null, 0L);
        TestWaiverRepository.Waiver w2 = new TestWaiverRepository.Waiver(wId2, "P1", "M_UNKNOWN", "ACME-TC-UNIT-0002",
                TestWaiverKind.FLAKY, "flaky", TestWaiverState.APPROVED, "author", NOW,
                "rev", NOW, "ok", 1L);
        when(h.waivers.waiverPage("P1", "M_UNKNOWN", TestWaiverState.REQUESTED, null, null, 2))
                .thenReturn(List.of(w1, w2));
        when(h.cases.cases(any())).thenReturn(Map.of());

        ListView<WaiverItemView> wv = h.screens.waivers(new WaiversListRequest("P1", "M_UNKNOWN", "REQUESTED", 1, null));
        assertThat(wv.page().truncated()).isTrue();
        MilestoneSummaryView summary = (MilestoneSummaryView) Objects.requireNonNull(wv.data().get("milestoneSummary"));
        assertThat(summary.milestoneId()).isEqualTo("M_UNKNOWN");
        assertThat(summary.milestoneName()).isEqualTo("M_UNKNOWN");
        assertThat(summary.hasCases()).isTrue();
        assertThat(summary.members()).isEqualTo(20);
        assertThat(summary.met()).isEqualTo(1);
        assertThat(summary.failed()).isEqualTo(11);
        assertThat(summary.notRun()).isEqualTo(3);
        assertThat(summary.waived()).isEqualTo(5);
        assertThat(summary.unmet()).isEqualTo(19);
        assertThat(summary.hasMoreUnmet()).isTrue();
        assertThat(summary.unmetPreview()).hasSize(10);
        assertThat(summary.unmetPreview().getFirst()).isEqualTo(
                new UnmetCaseView("ACME-TC-UNIT-0001", "UNIT", "Case 1", "k1", "FAIL"));

        // Using the produced waiverCursor exercises parseCursorInstant valid path!
        when(h.waivers.waiverPage(eq("P1"), eq("M_UNKNOWN"), eq(TestWaiverState.REQUESTED), eq(NOW), eq(wId1), eq(2)))
                .thenReturn(List.of());
        ListView<WaiverItemView> wv2 = h.screens.waivers(new WaiversListRequest("P1", "M_UNKNOWN", "REQUESTED", 1,
                wv.page().nextCursor()));
        assertThat(wv2.page().items()).isEmpty();

        // Malformed waiver cursor sortKey (empty & non-ISO) throws CURSOR_DAMAGED!
        PageCursor validCur = PageCursor.decode(wv.page().nextCursor(), PageCursor.Kind.TESTS);
        String sortKey = Objects.requireNonNull(validCur.sortKey());
        String prefix = sortKey.substring(0, sortKey.indexOf(':') + 1);
        String blankInstantCursor = new PageCursor(PageCursor.Kind.TESTS, prefix, wId1).encode();
        String badInstantCursor = new PageCursor(PageCursor.Kind.TESTS, prefix + "not-an-instant", wId1).encode();
        assertThatThrownBy(() -> h.screens.waivers(new WaiversListRequest("P1", "M_UNKNOWN", "REQUESTED", 1,
                blankInstantCursor)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        assertThatThrownBy(() -> h.screens.waivers(new WaiversListRequest("P1", "M_UNKNOWN", "REQUESTED", 1,
                badInstantCursor)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        // decideWaiver: the failure callback keeps the key the form sent; a blank key is refused before the decision.
        when(h.consoleTests.decideWaiver(eq(OWNER), any(), any(), any(), any(), any()))
                .thenReturn(new TransitionResult(WriteStatus.COMMITTED, "test_waiver", wId1, "REQUESTED", "APPROVED",
                        1L, 10L, "owner", "owner", null, null));
        when(h.waivers.find(wId1)).thenReturn(Optional.of(w1));
        when(h.waivers.waiverPage(eq("P1"), any(), isNull(), isNull(), isNull(), eq(51))).thenReturn(List.of(w1, w2));

        AtomicReference<@Nullable Supplier<ListView<WaiverItemView>>> waiverFail = new AtomicReference<>();
        // Lowercase/trimmed waiver decision input returns canonical applied state from TransitionResult.to().
        WaiverDecisionForm wfLowercase = new WaiverDecisionForm(wId1, " approved ", 0L, "ok", "op-123", "P1", "M1");
        var appliedOutcome = h.screens.decideWaiver(OWNER, wfLowercase, 50, waiverFail::set);
        assertThat(appliedOutcome.milestoneId()).isEqualTo("M1");
        assertThat(appliedOutcome.decision()).isEqualTo("APPROVED");
        ListView<WaiverItemView> reRendered = Objects.requireNonNull(waiverFail.get()).get();
        assertThat(reRendered.data()).containsEntry("failedWaiverId", wId1);
        assertThat(reRendered.page().items().getFirst().operationKey()).isEqualTo("op-123");

        WaiverDecisionForm wfBlankKey = new WaiverDecisionForm(wId1, "REJECTED", 0L, "no", "   ", "P1", null);
        assertThatThrownBy(() -> h.screens.decideWaiver(OWNER, wfBlankKey, 50, waiverFail::set))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("operationKey");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
                });
        verify(h.consoleTests, never()).decideWaiver(any(), eq("   "), any(), any(), any(), any());
        assertThat(Objects.requireNonNull(waiverFail.get()).get().page().items().getFirst().operationKey())
                .isNotBlank().isNotEqualTo("   ");

        // Cross-project / unknown returnMilestoneId is stripped so decideWaiver never redirects to another project's milestone
        WaiverDecisionForm wfForeignMs = new WaiverDecisionForm(wId1, "APPROVED", 0L, "ok", "op-foreign", "P1", "M_FOREIGN");
        assertThat(h.screens.decideWaiver(OWNER, wfForeignMs, 50, waiverFail::set).milestoneId()).isNull();

        // bulkLinkActiveCases & carryOverCases register failure callbacks and delegate to ConsoleTestService.
        when(h.consoleTests.bulkLinkActiveCases(OWNER, "P1", "M1", "op-bulk-1"))
                .thenReturn(new BulkLinkResult("P1", "M1", 3, 1));
        assertThat(h.screens.bulkLinkActiveCases(OWNER, "P1", "M1", "op-bulk-1", 50, waiverFail::set).linkedCount())
                .isEqualTo(3);
        assertThat(Objects.requireNonNull(waiverFail.get()).get().testsEnabled()).isTrue();
        assertThat(Objects.requireNonNull(waiverFail.get()).get().data())
                .containsEntry("bulkLinkOperationKey", "op-bulk-1");
        assertThatThrownBy(() -> h.screens.bulkLinkActiveCases(OWNER, "P1", "M1", "   ", 50, waiverFail::set))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("operationKey");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
                });
        assertThat(Objects.requireNonNull(Objects.requireNonNull(waiverFail.get()).get().data()
                .get("bulkLinkOperationKey")).toString())
                .isNotBlank().isNotEqualTo("   ");

        when(h.consoleTests.carryOverCases(OWNER, "P1", "M0", "M1", "op-carry-1"))
                .thenReturn(new BulkLinkResult("P1", "M1", 2, 0));
        assertThat(h.screens.carryOverCases(OWNER, "P1", "M0", "M1", "op-carry-1", 50, waiverFail::set).linkedCount())
                .isEqualTo(2);
        assertThat(Objects.requireNonNull(waiverFail.get()).get().testsEnabled()).isTrue();
        assertThat(Objects.requireNonNull(waiverFail.get()).get().data())
                .containsEntry("carryOverOperationKey", "op-carry-1");
        assertThatThrownBy(() -> h.screens.carryOverCases(OWNER, "P1", "M0", "M1", "   ", 50, waiverFail::set))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("operationKey");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
                });
        assertThat(Objects.requireNonNull(Objects.requireNonNull(waiverFail.get()).get().data()
                .get("carryOverOperationKey")).toString())
                .isNotBlank().isNotEqualTo("   ");
    }

    @Test
    void runsAndRunDetailCoverPaginationFallbacksAndNullGuards() {
        Harness h = harness();
        when(h.choices.projects()).thenReturn(List.of(enabledProject()));

        // runs: unknown milestone fallback, truncated page, FAILED_IMPORT ingest error + CI gate exclusion.
        TestRunRepository.Run failRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M_X", 1, "rk1",
                "sha", "env", TestRunSource.CI, "sub", "ref", "sha", 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                "ci:1", NOW, null, 0L);
        TestRunRepository.Run okRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M_X", 2, "rk2",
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
                .satisfies(refusal("run_id", ValidationReason.TEST_ID_FORMAT, "<PROJECT_CODE>-TR-<number>"));
        when(h.runs.run("ACME-TR-0002")).thenReturn(Optional.of(okRun));
        when(h.ingests.ofRun("ACME-TR-0002")).thenReturn(Optional.empty());
        when(h.runs.shardsOf("ACME-TR-0002")).thenReturn(List.of(new TestRunRepository.Shard(1, "sha", 2)));
        when(h.runs.resultPage("ACME-TR-0002", "", true, TestOutcome.FAIL, "q", 2)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-UNIT-0001", 1, TestOutcome.FAIL, false, 1, 5L, "bad"),
                new TestRunRepository.Result("ACME-TC-UNIT-0002", 1, TestOutcome.FAIL, false, 1, 5L, "bad2")));
        when(h.cases.cases(List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of());
        when(h.milestoneRepo.names(List.of("M_X"))).thenReturn(Map.of("M_X", "vX"));
        PageModel runDetail = h.screens.runDetail(new RunDetailRequest(" ACME-TR-0002 ", true, "FAIL", "q", 1, null));
        assertThat(runDetail.attributes()).containsKeys("run", "shards", "resultsPage");
    }

    @Test
    void untruncatedViewsNavStatesAndBlankFiltersCoverRemainingBranches() {
        Harness h = harness();
        ProjectView p1 = enabledProject();
        ProjectView pDis = disabledProject();
        when(h.choices.projects()).thenReturn(List.of(p1, pDis));
        when(h.cases.frameworks("P1")).thenReturn(List.of("junit5"));
        when(h.milestones.list("P1", true)).thenReturn(List.of(
                new MilestoneService.Milestone("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));

        // cases() with explicit blank-padded project, blank filters, untruncated slice with null tags.
        TestCaseRepository.Case nullTagCase = tc("ACME-TC-UNIT-0010", "P1", "UNIT", 10, "T10", "pkg.B.t1()", null, null,
                TestCaseState.ACTIVE);
        when(h.cases.casePage("P1", null, null, null, null, null, null, 0L, 11)).thenReturn(List.of(nullTagCase));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-UNIT-0010"))).thenReturn(Map.of());
        var untruncCases = h.screens.cases(
                new CaseListRequest("  P1  ", "   ", "   ", "   ", "   ", "   ", "   ", 10, null));
        assertThat(untruncCases.page().truncated()).isFalse();
        assertThat(untruncCases.page().items().getFirst().tags()).isEmpty();
        assertThat(untruncCases.page().items().getFirst().manualCase()).isFalse();

        // caseDetail() with populated caseMilestones, untruncated results, and testsDisabled project.
        when(h.attributes.of("P_DIS")).thenReturn(new ProjectAttributes("P_DIS", List.of(), List.of()));
        TestCaseRepository.Case disCase = tc("ACME-TC-UNIT-0011", "P_DIS", "UNIT", 11, "T11", "pkg.C.t1()", null, null,
                TestCaseState.ACTIVE);
        when(h.cases.findCase("ACME-TC-UNIT-0011")).thenReturn(Optional.of(disCase));
        when(h.cases.aliasesByCase("P_DIS", "ACME-TC-UNIT-0011")).thenReturn(List.of());
        when(h.cases.caseMilestones("P_DIS", "ACME-TC-UNIT-0011")).thenReturn(List.of(
                new TestCaseRepository.CaseMilestone("M1", false, 0L, "author", NOW)));
        when(h.scopes.ownersOfCase("P_DIS", "ACME-TC-UNIT-0011", 50)).thenReturn(List.of());
        when(h.waivers.ofCase("P_DIS", "ACME-TC-UNIT-0011", 50)).thenReturn(List.of());
        when(h.runs.caseResultsPage("P_DIS", "ACME-TC-UNIT-0011", Long.MAX_VALUE, 11)).thenReturn(List.of());
        when(h.milestoneRepo.names(any())).thenReturn(Map.of("M1", "1.0"));
        PageModel disDetail = Objects.requireNonNull(h.screens.caseDetail("ACME-TC-UNIT-0011", 10, null).page());
        assertThat(disDetail.attributes().get("testsDisabledNotice")).isEqualTo(true);

        // waivers() with blank milestoneId/waiverState, empty summary (hasCases=false), and populated summary (hasMoreUnmet=false).
        when(h.waivers.waiverPage("P1", null, null, null, null, 11)).thenReturn(List.of());
        ListView<WaiverItemView> allWaivers = h.screens.waivers(new WaiversListRequest("P1", "   ", "   ", 10, null));
        assertThat(allWaivers.page().truncated()).isFalse();
        assertThat(allWaivers.data()).doesNotContainKey("milestoneSummary");

        when(h.standings.milestoneCoverage("P1", "M1", 10)).thenReturn(
                new TestStandings.MilestoneCoverage(false, 0, 0, 0, 0, 0, 0, List.of(), false));
        when(h.waivers.waiverPage("P1", "M1", null, null, null, 11)).thenReturn(List.of());
        ListView<WaiverItemView> emptyMsWaivers = h.screens.waivers(new WaiversListRequest("P1", "M1", null, 10, null));
        assertThat(((MilestoneSummaryView) Objects.requireNonNull(emptyMsWaivers.data().get("milestoneSummary")))
                .hasCases()).isFalse();

        when(h.standings.milestoneCoverage("P1", "M1", 10)).thenReturn(
                new TestStandings.MilestoneCoverage(true, 5, 5, 0, 0, 0, 0, List.of(), false));
        ListView<WaiverItemView> metMsWaivers = h.screens.waivers(new WaiversListRequest("P1", "M1", null, 10, null));
        MilestoneSummaryView metSummary = (MilestoneSummaryView) Objects.requireNonNull(
                metMsWaivers.data().get("milestoneSummary"));
        assertThat(metSummary.hasCases()).isTrue();
        assertThat(metSummary.members()).isEqualTo(5);
        assertThat(metSummary.met()).isEqualTo(5);
        assertThat(metSummary.unmet()).isZero();
        assertThat(metSummary.hasMoreUnmet()).isFalse();

        // runs() with blank filters, untruncated list with zero FAILED_IMPORT runs, and ciGate=ON (not excluded).
        ProjectAttrDef ciGateDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CI_GATE, "CI", "CI", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(h.attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(ciGateDef),
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y"))));
        TestRunRepository.Run ciOkRun = new TestRunRepository.Run("ACME-TR-0010", "P1", "M1", 10, "rk10",
                "sha", "env", TestRunSource.CI, "s", "r", "c", 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "ci:1", NOW, NOW, 1L);
        when(h.runs.runPage("P1", null, null, null, Long.MAX_VALUE, 11)).thenReturn(List.of(ciOkRun));
        var untruncRuns = h.screens.runs(new RunListRequest("P1", "   ", "   ", "   ", 10, null));
        assertThat(untruncRuns.page().truncated()).isFalse();
        assertThat(untruncRuns.page().items().getFirst().ciGateExcluded()).isFalse();

        // runDetail() with blank outcome/q, present ingest (no errorText and with errorText), empty results & populated catalog case.
        when(h.runs.run("ACME-TR-0010")).thenReturn(Optional.of(ciOkRun));
        when(h.milestoneRepo.names(List.of("M1"))).thenReturn(Map.of("M1", "1.0"));
        when(h.ingests.ofRun("ACME-TR-0010")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-ok", "P1", "M1",
                "ACME-TR-0010", "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.PARSED, null, null,
                "ci:1", NOW, NOW)));
        when(h.runs.shardsOf("ACME-TR-0010")).thenReturn(List.of());
        when(h.runs.resultPage("ACME-TR-0010", "", false, null, null, 11)).thenReturn(List.of());
        PageModel emptyRd = h.screens.runDetail(new RunDetailRequest("ACME-TR-0010", false, "   ", "   ", 10, null));
        assertThat(((RunItemView) Objects.requireNonNull(emptyRd.attributes().get("run"))).ingestError()).isNull();

        when(h.ingests.ofRun("ACME-TR-0010")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-warn", "P1", "M1",
                "ACME-TR-0010", "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.FAILED, 1L, "warn",
                "ci:1", NOW, NOW)));
        when(h.runs.resultPage("ACME-TR-0010", "", false, null, null, 11)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-UNIT-0010", 1, TestOutcome.PASS, false, 1, 5L, null)));
        when(h.cases.cases(List.of("ACME-TC-UNIT-0010"))).thenReturn(Map.of("ACME-TC-UNIT-0010", nullTagCase));
        PageModel popRd = h.screens.runDetail(new RunDetailRequest("ACME-TR-0010", false, null, null, 10, null));
        assertThat(((RunItemView) Objects.requireNonNull(popRd.attributes().get("run"))).ingestError()).isNotNull();
    }

    @Test
    void selectProjectHonorsActiveDefaultProjectOverAlphabeticalOrder() {
        Harness h = harness();
        ProjectView aProj = new ProjectView("A_PROJ", "AP", "Alpha", "Alpha", true, 1L, true, Map.of(), true, true,
                0L, null, "NONE", false);
        ProjectView zProjDefault = new ProjectView("Z_PROJ", "ZP", "Zeta", "Zeta", true, 1L, true, Map.of(), true, true,
                0L, null, "NONE", true);
        when(h.choices.projects()).thenReturn(List.of(aProj, zProjDefault));
        when(h.cases.frameworks("Z_PROJ")).thenReturn(List.of());
        when(h.cases.casePage(eq("Z_PROJ"), any(), any(), any(), any(), any(), any(), anyLong(), eq(11)))
                .thenReturn(List.of());

        var result = h.screens.cases(new CaseListRequest(null, null, null, null, null, null, null, 10, null));
        assertThat(result.choice().selected()).isEqualTo("Z_PROJ");
        assertThat(result.choice().projects()).extracting(ProjectView::id).containsExactly("Z_PROJ", "A_PROJ");

        // When the default project has tests disabled, select the first active tests-enabled project while keeping default first in dropdown
        ProjectView zDisabledDefault = new ProjectView("Z_PROJ", "ZP", "Zeta", "Zeta", true, 1L, true, Map.of(), false,
                false, 0L, null, "NONE", true);
        when(h.choices.projects()).thenReturn(List.of(aProj, zDisabledDefault));
        when(h.cases.frameworks("A_PROJ")).thenReturn(List.of());
        when(h.cases.casePage(eq("A_PROJ"), any(), any(), any(), any(), any(), any(), anyLong(), eq(11)))
                .thenReturn(List.of());

        var fallback = h.screens.cases(new CaseListRequest(null, null, null, null, null, null, null, 10, null));
        assertThat(fallback.choice().selected()).isEqualTo("A_PROJ");
        assertThat(fallback.choice().projects()).extracting(ProjectView::id).containsExactly("Z_PROJ", "A_PROJ");
    }
}
