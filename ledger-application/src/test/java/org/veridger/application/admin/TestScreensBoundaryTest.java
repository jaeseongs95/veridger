// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import org.veridger.application.support.TestBeans;
import org.veridger.domain.value.FilterValues;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.TestCaseScreens.CaseDetailResult;
import org.veridger.application.admin.TestCaseScreens.EditCaseForm;
import org.veridger.application.admin.TestCaseScreens.NewCaseForm;
import org.veridger.application.admin.TestRunScreens.RunDetailRequest;
import org.veridger.application.admin.TestRunScreens.RunItemView;
import org.veridger.application.admin.TestRunScreens.RunListRequest;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.application.read.TestReadService;
import org.veridger.application.tests.CoverageReads;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestRunRepository.ResultGroup;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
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
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;

@VeridgerKind("UNIT")
class TestScreensBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("admin");

    private record Harness(TestScreens screens, TestCaseScreens caseScreens, TestRunScreens runScreens, ChoiceLists choices, MilestoneService milestones,
            MilestoneRepository milestoneRepo, ProjectAttributeService attributes, TestCaseRepository cases,
            LinkedTestRepository linkedTests, SpecRepository specs,
            TestRunRepository runs, TestScopeRepository scopes,
            TestIngestRepository ingests, Cursors cursors, ConsoleTestService consoleTests) {
    }

    private static Harness harness() {
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        LinkedTestRepository linkedTests = mock(LinkedTestRepository.class);
        SpecRepository specs = mock(SpecRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        Cursors cursors = TestBeans.assemble(Cursors.class, List.of());
        ConsoleTestService consoleTests = mock(ConsoleTestService.class);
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
        TestTagRepository tags = mock(TestTagRepository.class);
        TestScreens screens = TestBeans.assemble(TestScreens.class, List.of(choices, milestones, cases, linkedTests, tags,
                specs, scopes, consoleTests));
        TestCaseScreens caseScreens = TestBeans.assemble(TestCaseScreens.class, List.of(choices, milestones, milestoneRepo,
                cases, linkedTests, tags, specs, scopes, runs, consoleTests, mock(LinkRepository.class),
                mock(EntityLookupRepository.class), mock(RecordEvidence.class)));
        TestRunScreens runScreens = TestBeans.assemble(TestRunScreens.class, List.of(choices, milestoneRepo, attributes, cases,
                runs, ingests, mock(CoverageReads.class)));
        return new Harness(screens, caseScreens, runScreens, choices, milestones, milestoneRepo, attributes, cases, linkedTests, specs,
                runs, scopes, ingests, cursors, consoleTests);
    }

    private static ProjectView enabledProject() {
        return ProjectView.of("P1", "ACME", "Acme", "Acme", true, 1L, true, Map.of(), true, true);
    }

    private static ProjectView disabledProject() {
        return ProjectView.of("P_DIS", "DIS", "Dis", "Dis", true, 1L, true, Map.of(), false, false);
    }

    /** The catalog of the project that the screen chooses with the filters that are given, ten cases a page. */
    private static CaseListRequest list(@Nullable String kind, @Nullable String state, @Nullable String priority,
            @Nullable String q) {
        return new CaseListRequest(null, null, FilterValues.one(kind), FilterValues.one(state), FilterValues.one(priority), null, false, q, 10, null, false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5823")
    @Test
    void casesSelectProjectValidationCaseDetailRedirectAndMutationsCoverAllBranches() {
        Harness h = harness();

        // selectProject(null) with no projects -> empty disabled list; with disabled-only -> fallback; with enabled -> picks first enabled.
        when(h.choices.projects()).thenReturn(List.of());
        assertThat(h.screens.cases(list(null, null, null, null)).testsEnabled()).isFalse();
        assertThat(h.caseScreens.newCaseForm(null).attributes().get("testsEnabled")).isEqualTo(false);

        when(h.choices.projects()).thenReturn(List.of(disabledProject()));
        assertThat(h.screens.cases(list(null, null, null, null)).testsEnabled()).isFalse();

        when(h.choices.projects()).thenReturn(List.of(disabledProject(), enabledProject()));
        // Query too long (> 200), invalid case state, and invalid priority throw ValidationException.
        assertThatThrownBy(() -> h.screens.cases(list(null, null, null, "a".repeat(201))))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));
        assertThatThrownBy(() -> h.screens.cases(list(null, "BOGUS", null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> h.screens.cases(list(null, null, "P9", null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        assertThatThrownBy(() -> h.screens.cases(list("unit", null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT));

        // Every filter reaches the repository, the test of a case is shown, and a truncated page produces nextCursor.
        TestCaseRepository.Case c1 = TestCases.active("ACME-TC-MANUAL-0001", "P1");
        TestCaseRepository.Case c2 = TestCases.of("ACME-TC-UNIT-0002", "P1", TestCaseState.RETIRED);
        when(h.cases.casePage("P1", new TestCaseRepository.CaseFilter("M1", List.of("UNIT"), List.of(TestCaseState.RETIRED),
                List.of(TestCasePriority.P2), null, List.of("SMOKE"), true, "pkg", false), 0L, 2)).thenReturn(List.of(c1, c2));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-MANUAL-0001"))).thenReturn(Map.of(
                "ACME-TC-MANUAL-0001", List.of(new TestCaseRepository.CaseMilestone("M1", false, 0L, "author", NOW))));
        var listView = h.screens.cases(new CaseListRequest(null, "M1", List.of("UNIT"), List.of("retired"), List.of("P2"), List.of(" SMOKE "), true, " pkg ", 1,
                null, false));
        assertThat(listView.page().truncated()).isTrue();
        assertThat(listView.page().nextCursor()).isNotNull();
        assertThat(listView.page().items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo("ACME-TC-MANUAL-0001");
            assertThat(item.test()).isNull();
        });

        // Cursor encoded for q="pkg" must be rejected when reused with a different search query q="other"
        String cursorForPkg = listView.page().nextCursor();
        assertThatThrownBy(() -> h.screens.cases(new CaseListRequest(null, "M1", List.of("UNIT"), List.of("retired"), List.of("P2"), List.of("SMOKE"), true, "other",
                1, cursorForPkg, false)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.CURSOR_OTHER_FILTERS));
        // so must the cursor of the cases without a test, when every case is asked for
        assertThatThrownBy(() -> h.screens.cases(new CaseListRequest(null, "M1", List.of("UNIT"), List.of("retired"), List.of("P2"), List.of("SMOKE"), false, "pkg",
                1, cursorForPkg, false)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.CURSOR_OTHER_FILTERS));

        // caseDetail: null id rejected; pre-v17 prior_id redirects 302 when found and throws NOT_FOUND when absent.
        assertThatThrownBy(() -> h.caseScreens.caseDetail(null, 10, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("case_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_ID_FORMAT);
                });
        when(h.cases.findByPriorId("ACME-TC-000002")).thenReturn(Optional.of(c2));
        CaseDetailResult redirected = h.caseScreens.caseDetail(" ACME-TC-000002 ", 10, null);
        assertThat(redirected.page()).isNull();
        assertThat(redirected.redirectToId()).isEqualTo("ACME-TC-UNIT-0002");

        // Case-variant pre-v17 id does not match uppercase prior_id lookups.
        assertThatThrownBy(() -> h.caseScreens.caseDetail("acme-TC-000002", 10, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("case_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_ID_FORMAT);
                });
        verify(h.cases, never()).findByPriorId("acme-TC-000002");

        AtomicReference<@Nullable Supplier<PageModel>> unusedFailure = new AtomicReference<>();
        when(h.cases.findByPriorId("ACME-TC-000099")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> h.caseScreens.caseDetail("ACME-TC-000099", 10, null))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        EditCaseForm missingPriorEdit = new EditCaseForm("P1", "ACME-TC-000099", 1L, "t", null, "p", null, null, null,
                null, null, null, null, null, "active", "r", "op-miss-1");
        assertThatThrownBy(() -> h.caseScreens.editCase(OWNER, missingPriorEdit, unusedFailure::set))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> h.caseScreens.changeCaseMilestone(OWNER, "ACME-TC-000099", "M1", false, "op-miss-2",
                unusedFailure::set))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Canonical caseDetail: empty milestones, incoming/outgoing aliases, truncated results, null publishedAt.
        when(h.cases.findCase("ACME-TC-UNIT-0002")).thenReturn(Optional.of(c2));
        when(h.cases.aliasesByCase("P1", "ACME-TC-UNIT-0002")).thenReturn(List.of(
                new TestCaseRepository.CaseAlias("ACME-TC-UNIT-0001", "ACME-TC-UNIT-0002", "author", NOW),
                new TestCaseRepository.CaseAlias("ACME-TC-UNIT-0002", "ACME-TC-UNIT-0003", "author", NOW)));
        when(h.cases.caseMilestones("P1", "ACME-TC-UNIT-0002")).thenReturn(List.of());
        when(h.linkedTests.ofCases("P1", List.of("ACME-TC-UNIT-0002"))).thenReturn(Map.of("ACME-TC-UNIT-0002",
                new LinkedTestRepository.LinkedTest("ACME-TC-UNIT-0002", "backend", "pkg.A.t2()", "junit5", "src/A.java",
                        true)));
        when(h.scopes.ownersOfCases("P1", List.of("ACME-TC-UNIT-0002"))).thenReturn(Map.of("ACME-TC-UNIT-0002",
                List.of(new TestScopeRepository.Owner("ISSUE", "ACME-I-0001"))));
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
        CaseDetailResult detailResult = h.caseScreens.caseDetail(" ACME-TC-UNIT-0002 ", 1, null);
        assertThat(detailResult.redirectToId()).isNull();
        assertThat(Objects.requireNonNull(detailResult.page()).attributes())
                .containsKeys("aliases", "resultsPage", "indirectRecords", "editForm", "caseSpecs")
                .containsEntry("checkedRecords", List.of(new TestReadService.CheckRef("issue", "ACME-I-0001")));
        assertThat(((TestCaseViews.CaseItemView) Objects.requireNonNull(detailResult.page().attributes().get("testCase")))
                .test()).isEqualTo(new TestCaseViews.CaseTestView("pkg.A.t2()", "backend", "junit5", "src/A.java", true));

        // caseDetail with zero results & zero milestones skips milestoneRepo.names.
        when(h.runs.caseResultsPage("P1", "ACME-TC-UNIT-0002", Long.MAX_VALUE, 11)).thenReturn(List.of());
        assertThat(Objects.requireNonNull(h.caseScreens.caseDetail("ACME-TC-UNIT-0002", 10, null).page()).attributes())
                .containsKey("testCase");

        // createCase, editCase, and changeCaseMilestone register failure callbacks and pass exact title/purpose to ConsoleTestService.
        when(h.consoleTests.createCase(eq(OWNER), any()))
                .thenReturn(new TestCaseSaveResult(WriteStatus.COMMITTED, "P1", "ACME-TC-MANUAL-0003", "MANUAL", "Title",
                        "ACTIVE", 1L, List.of("M1"), 10L, "owner", "owner"));
        AtomicReference<@Nullable Supplier<PageModel>> failureRef = new AtomicReference<>();
        NewCaseForm form = new NewCaseForm("P1", "MANUAL", "Title", null, "Purpose", null, "Inputs", null, null, "Postconditions",
                "Environment", "P2", List.of("SMOKE"), List.of("M1"), "op-create-1");
        assertThat(h.caseScreens.createCase(OWNER, form, failureRef::set)).isEqualTo("ACME-TC-MANUAL-0003");
        org.mockito.ArgumentCaptor<org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand> createCaptor =
                org.mockito.ArgumentCaptor.forClass(org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand.class);
        verify(h.consoleTests).createCase(eq(OWNER), createCaptor.capture());
        assertThat(createCaptor.getValue().title()).isEqualTo("Title");
        assertThat(createCaptor.getValue().purpose()).isEqualTo("Purpose");
        assertThat(createCaptor.getValue().inputs()).isEqualTo("Inputs");
        assertThat(createCaptor.getValue().postconditions()).isEqualTo("Postconditions");
        assertThat(createCaptor.getValue().environment()).isEqualTo("Environment");
        assertThat(createCaptor.getValue().operationKey()).isEqualTo("op-create-1");
        assertThat(Objects.requireNonNull(failureRef.get()).get().attributes().get("caseForm")).isEqualTo(form);

        when(h.consoleTests.editCase(eq(OWNER), any()))
                .thenReturn(new TestCaseSaveResult(WriteStatus.COMMITTED, "P1", "ACME-TC-UNIT-0002", "UNIT", "Updated",
                        "ACTIVE", 2L, List.of(), 11L, "owner", "owner"));
        when(h.runs.caseResultsPage("P1", "ACME-TC-UNIT-0002", Long.MAX_VALUE, 51)).thenReturn(List.of());
        EditCaseForm editForm = new EditCaseForm("P1", "ACME-TC-UNIT-0002", 1L, "Updated", null, "New purpose", null, "Inputs",
                null, null, "Postconditions", "Environment", "P1", List.of("SMOKE"), "active", "clarify", "op-edit-1");
        assertThat(h.caseScreens.editCase(OWNER, editForm, failureRef::set)).isEqualTo("ACME-TC-UNIT-0002");
        org.mockito.ArgumentCaptor<org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand> editCaptor =
                org.mockito.ArgumentCaptor.forClass(org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand.class);
        verify(h.consoleTests).editCase(eq(OWNER), editCaptor.capture());
        assertThat(editCaptor.getValue().title()).isEqualTo("Updated");
        assertThat(editCaptor.getValue().purpose()).isEqualTo("New purpose");
        assertThat(editCaptor.getValue().inputs()).isEqualTo("Inputs");
        assertThat(editCaptor.getValue().postconditions()).isEqualTo("Postconditions");
        assertThat(editCaptor.getValue().environment()).isEqualTo("Environment");
        assertThat(editCaptor.getValue().operationKey()).isEqualTo("op-edit-1");
        assertThat(Objects.requireNonNull(failureRef.get()).get().attributes().get("editFormFailed")).isEqualTo(true);

        h.caseScreens.changeCaseMilestone(OWNER, "ACME-TC-UNIT-0002", "M1", false, "op-link-1", failureRef::set);
        verify(h.consoleTests).changeCaseMilestone(OWNER, "ACME-TC-UNIT-0002", "M1", false, "op-link-1");
        assertThat(Objects.requireNonNull(failureRef.get()).get().attributes().get("editFormFailed")).isEqualTo(false);

        assertThat(h.caseScreens.changeCaseSpec(OWNER, "ACME-TC-UNIT-0002", "ACME-S-0001", 1, true, "op-spec-1", failureRef::set))
                .isEqualTo("ACME-TC-UNIT-0002");
        verify(h.consoleTests).changeCaseSpec(OWNER, "ACME-TC-UNIT-0002", "ACME-S-0001", 1, true, "op-spec-1");

        // Migrated pre-v17 prior_id resolves to the canonical v17 id for edits and milestone links.
        EditCaseForm priorEdit = new EditCaseForm("P1", "ACME-TC-000002", 1L, "Updated", null, "New purpose", null, null,
                null, null, null, null, "P1", List.of("SMOKE"), "active", "clarify", "op-edit-prior");
        assertThat(h.caseScreens.editCase(OWNER, priorEdit, failureRef::set)).isEqualTo("ACME-TC-UNIT-0002");
        assertThat(h.caseScreens.changeCaseMilestone(OWNER, "ACME-TC-000002", "M1", false, "op-link-prior",
                failureRef::set)).isEqualTo("ACME-TC-UNIT-0002");
        verify(h.consoleTests).changeCaseMilestone(OWNER, "ACME-TC-UNIT-0002", "M1", false, "op-link-prior");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5825")
    @Test
    void runsAndRunDetailCoverPaginationFallbacksAndNullGuards() {
        Harness h = harness();
        when(h.choices.projects()).thenReturn(List.of(enabledProject()));

        // runs: truncated page, FAILED_IMPORT ingest error + CI gate exclusion.
        TestRunRepository.Run failRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M_X", 1, "rk1",
                "sha", "env", TestRunSource.CI, "sub", "ref", "sha", 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                "ci:1", NOW, null, 0L);
        TestRunRepository.Run okRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M_X", 2, "rk2",
                "sha", "env", TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "author", NOW, NOW, 1L);
        when(h.runs.runPage("P1", "M_X", List.of(TestRunState.FAILED_IMPORT), List.of(TestRunSource.CI), Long.MAX_VALUE, 2))
                .thenReturn(List.of(failRun, okRun));
        TestIngestRepository.Ingest errIngest = TestIngestRepository.Ingest.of("ing-1", "P1", "M_X", "ACME-TR-0001",
                "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.FAILED, 3L, "BAD_XML", "ci:1", NOW, NOW);
        when(h.ingests.latestOfRuns("P1", List.of("ACME-TR-0001"))).thenReturn(Map.of("ACME-TR-0001", errIngest));
        var runsView = h.runScreens.milestoneRuns(new RunListRequest("P1", "M_X", List.of("FAILED_IMPORT"), List.of("CI"), 1, null));
        assertThat(runsView.truncated()).isTrue();
        assertThat(runsView.items().getFirst().ingestError()).isNotNull();
        assertThat(runsView.items().getFirst().ciGateExcluded()).isTrue();

        // runDetail: null id rejected; valid run with truncated results and missing catalog case fallback.
        assertThatThrownBy(() -> h.runScreens.runDetail(new RunDetailRequest(null, false, null, null, 10, null)))
                .satisfies(refusal("run_id", ValidationReason.TEST_ID_FORMAT, "<PROJECT_CODE>-TR-<number>"));
        when(h.runs.run("ACME-TR-0002")).thenReturn(Optional.of(okRun));
        when(h.ingests.ofRun("P1", "ACME-TR-0002")).thenReturn(Optional.empty());
        when(h.runs.shardsOf("ACME-TR-0002")).thenReturn(List.of(new TestRunRepository.Shard(1, "sha", 2)));
        when(h.runs.gravestResultPage("ACME-TR-0002", ResultGroup.ERROR, "", true,
                List.of(TestOutcome.FAIL), "q", 2)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-UNIT-0001", 1, TestOutcome.FAIL, false, 1, 5L, "bad"),
                new TestRunRepository.Result("ACME-TC-UNIT-0002", 1, TestOutcome.FAIL, false, 1, 5L, "bad2")));
        when(h.cases.cases(List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of());
        TestCaseResult twoSystems = TestCaseResult.single("windows", TestOutcome.FAIL, false, 1, 5L, "bad")
                .mergedWith(TestCaseResult.single("ubuntu", TestOutcome.PASS, false, 1, 4L, null));
        when(h.runs.resultsAmong("ACME-TR-0002", List.of("ACME-TC-UNIT-0001")))
                .thenReturn(Map.of("ACME-TC-UNIT-0001", twoSystems));
        when(h.milestoneRepo.names(List.of("M_X"))).thenReturn(Map.of("M_X", "vX"));
        PageModel runDetail = h.runScreens.runDetail(new RunDetailRequest(" ACME-TR-0002 ", true, List.of("FAIL"), "q", 1, null));
        assertThat(runDetail.attributes()).containsKeys("run", "shards", "resultsPage");
        Page<?> results = (Page<?>) Objects.requireNonNull(runDetail.attributes().get("resultsPage"));
        assertThat(results.truncated()).isTrue();
        assertThat(results.items()).singleElement().isInstanceOfSatisfying(TestRunScreens.RunResultView.class, row -> {
            assertThat(row.outcome()).isEqualTo("FAIL");
            assertThat(row.partCount()).isEqualTo(2);
            assertThat(row.parts()).extracting(TestRunScreens.ResultPartView::variant).containsExactly("windows", "ubuntu");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5826")
    @Test
    void untruncatedViewsNavStatesAndBlankFiltersCoverRemainingBranches() {
        Harness h = harness();
        ProjectView p1 = enabledProject();
        ProjectView pDis = disabledProject();
        when(h.choices.projects()).thenReturn(List.of(p1, pDis));
        when(h.milestones.list("P1", true)).thenReturn(List.of(
                new MilestoneService.Milestone("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));

        // cases() with explicit blank-padded project, blank filters, untruncated slice without tags.
        TestCaseRepository.Case nullTagCase = TestCases.active("ACME-TC-UNIT-0010", "P1");
        when(h.cases.casePage("P1", TestCaseRepository.CaseFilter.ALL, 0L, 11)).thenReturn(List.of(nullTagCase));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-UNIT-0010"))).thenReturn(Map.of());
        var untruncCases = h.screens.cases(
                new CaseListRequest("  P1  ", "   ", List.of("   "), List.of("   "), List.of("   "), List.of("   "), false, "   ", 10, null, false));
        assertThat(untruncCases.page().truncated()).isFalse();
        assertThat(untruncCases.page().items().getFirst().tags()).isEmpty();

        // caseDetail() with populated caseMilestones, untruncated results, and testsDisabled project.
        when(h.attributes.of("P_DIS")).thenReturn(new ProjectAttributes("P_DIS", List.of(), List.of()));
        TestCaseRepository.Case disCase = TestCases.active("ACME-TC-UNIT-0011", "P_DIS");
        when(h.cases.findCase("ACME-TC-UNIT-0011")).thenReturn(Optional.of(disCase));
        when(h.cases.aliasesByCase("P_DIS", "ACME-TC-UNIT-0011")).thenReturn(List.of());
        when(h.cases.caseMilestones("P_DIS", "ACME-TC-UNIT-0011")).thenReturn(List.of(
                new TestCaseRepository.CaseMilestone("M1", false, 0L, "author", NOW)));
        when(h.runs.caseResultsPage("P_DIS", "ACME-TC-UNIT-0011", Long.MAX_VALUE, 11)).thenReturn(List.of());
        when(h.milestoneRepo.names(any())).thenReturn(Map.of("M1", "1.0"));
        PageModel disDetail = Objects.requireNonNull(h.caseScreens.caseDetail("ACME-TC-UNIT-0011", 10, null).page());
        assertThat(disDetail.attributes().get("testsNavProject")).isEqualTo("P_DIS");

        // milestoneRuns() with blank filters, untruncated list with zero FAILED_IMPORT runs, and ciGate=ON (not excluded).
        ProjectAttrDef ciGateDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CI_GATE, "CI", "CI", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(h.attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(ciGateDef),
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y"))));
        TestRunRepository.Run ciOkRun = new TestRunRepository.Run("ACME-TR-0010", "P1", "M1", 10, "rk10",
                "sha", "env", TestRunSource.CI, "s", "r", "c", 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                "ci:1", NOW, NOW, 1L);
        when(h.runs.runPage("P1", "M1", List.of(), List.of(), Long.MAX_VALUE, 11)).thenReturn(List.of(ciOkRun));
        var untruncRuns = h.runScreens.milestoneRuns(new RunListRequest("P1", "M1", List.of("   "), List.of("   "), 10, null));
        assertThat(untruncRuns.truncated()).isFalse();
        assertThat(untruncRuns.items().getFirst().ciGateExcluded()).isFalse();

        // runDetail() with blank outcome/q, present ingest (no errorText and with errorText), empty results & populated catalog case.
        when(h.runs.run("ACME-TR-0010")).thenReturn(Optional.of(ciOkRun));
        when(h.milestoneRepo.names(List.of("M1"))).thenReturn(Map.of("M1", "1.0"));
        when(h.ingests.ofRun("P1", "ACME-TR-0010")).thenReturn(Optional.of(TestIngestRepository.Ingest.of("ing-ok", "P1", "M1",
                "ACME-TR-0010", "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.PARSED, null, null,
                "ci:1", NOW, NOW)));
        when(h.runs.shardsOf("ACME-TR-0010")).thenReturn(List.of());
        when(h.runs.gravestResultPage("ACME-TR-0010", ResultGroup.ERROR, "", false,
                List.of(), null, 11)).thenReturn(List.of());
        PageModel emptyRd = h.runScreens.runDetail(new RunDetailRequest("ACME-TR-0010", false, List.of("   "), "   ", 10, null));
        assertThat(((RunItemView) Objects.requireNonNull(emptyRd.attributes().get("run"))).ingestError()).isNull();

        when(h.ingests.ofRun("P1", "ACME-TR-0010")).thenReturn(Optional.of(TestIngestRepository.Ingest.of("ing-warn", "P1", "M1",
                "ACME-TR-0010", "sha", 10, TestIngestFormat.JUNIT_XML, "1", TestIngestState.FAILED, 1L, "warn",
                "ci:1", NOW, NOW)));
        when(h.runs.gravestResultPage("ACME-TR-0010", ResultGroup.ERROR, "", false,
                List.of(), null, 11)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-UNIT-0010", 1, TestOutcome.PASS, false, 1, 5L, null)));
        when(h.cases.cases(List.of("ACME-TC-UNIT-0010"))).thenReturn(Map.of("ACME-TC-UNIT-0010", nullTagCase));
        when(h.runs.resultsAmong("ACME-TR-0010", List.of("ACME-TC-UNIT-0010"))).thenReturn(Map.of("ACME-TC-UNIT-0010",
                TestCaseResult.single(null, TestOutcome.PASS, false, 1, 5L, null)));
        PageModel popRd = h.runScreens.runDetail(new RunDetailRequest("ACME-TR-0010", false, null, null, 10, null));
        assertThat(((RunItemView) Objects.requireNonNull(popRd.attributes().get("run"))).ingestError()).isNotNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6011")
    @Test
    void selectProjectHonorsActiveDefaultProjectOverAlphabeticalOrder() {
        Harness h = harness();
        ProjectView aProj = new ProjectView("A_PROJ", "AP", "Alpha", "Alpha", true, 1L, true, Map.of(), true, true,
                0L, null, "NONE", false);
        ProjectView zProjDefault = new ProjectView("Z_PROJ", "ZP", "Zeta", "Zeta", true, 1L, true, Map.of(), true, true,
                0L, null, "NONE", true);
        when(h.choices.projects()).thenReturn(List.of(aProj, zProjDefault));

        var result = h.screens.cases(list(null, null, null, null));
        assertThat(result.choice().selected()).isEqualTo("Z_PROJ");
        assertThat(result.choice().projects()).extracting(ProjectView::id).containsExactly("Z_PROJ", "A_PROJ");

        // When the default project has tests disabled, select the first active tests-enabled project while keeping default first in dropdown
        ProjectView zDisabledDefault = new ProjectView("Z_PROJ", "ZP", "Zeta", "Zeta", true, 1L, true, Map.of(), false,
                false, 0L, null, "NONE", true);
        when(h.choices.projects()).thenReturn(List.of(aProj, zDisabledDefault));

        var fallback = h.screens.cases(list(null, null, null, null));
        assertThat(fallback.choice().selected()).isEqualTo("A_PROJ");
        assertThat(fallback.choice().projects()).extracting(ProjectView::id).containsExactly("Z_PROJ", "A_PROJ");
    }
}
