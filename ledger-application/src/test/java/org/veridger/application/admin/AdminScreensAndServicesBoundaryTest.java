// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.support.TestBeans;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.TestGate;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit boundary tests for admin screens and services: {@link DetailScreens}, {@link ProjectScreens},
 * {@link VerificationScreens}, {@link MilestoneScreens}, {@link ItemStatusService}, {@link ProjectService},
 * and {@link CommonCodeService}.
 */
@VeridgerKind("UNIT")
class AdminScreensAndServicesBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(T0, ZoneOffset.UTC);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6005")
    @Test
    @DisplayName("DetailScreens covers task ruleCheckCompletion, empty/no-members/overflow/all-met testsCard branches")
    void detailScreensCoversAllTestsCardAndRuleWarningBranches() {
        DetailService details = mock(DetailService.class);
        MilestoneService milestones = mock(MilestoneService.class);
        ItemStatusService transitions = mock(ItemStatusService.class);
        AttachmentPanels attachmentPanels = mock(AttachmentPanels.class);
        VerificationReadService verifications = mock(VerificationReadService.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestScopeRepository testScopes = mock(TestScopeRepository.class);
        TestCaseRepository testCases = mock(TestCaseRepository.class);
        TestCompletionWaiverRepository testCompletionWaivers = mock(TestCompletionWaiverRepository.class);
        TestGate testGate = mock(TestGate.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);

        DetailService.TaskDetail taskDetail = new DetailService.TaskDetail(
                "P1-T-1", "P1", "Task 1", "", "", null, null, "ACTIVE", null, 1L, T0, T0, "claude:s1", null,
                List.of(), List.of(), List.of(), List.of());
        when(details.task("P1-T-1")).thenReturn(taskDetail);
        when(milestones.list("P1", true)).thenReturn(List.of());
        when(attachmentPanels.downloadableFilesByAttachment(any())).thenReturn(Map.of());
        when(verifications.forTarget(eq(HistoryEntity.TASK), eq("P1-T-1"), eq("P1"), anyInt()))
                .thenReturn(VerificationReadService.ForTarget.of(false, true, "NONE", null, List.of(), 0L, List.of()));
        when(transitions.choices(eq("task"), eq("P1-T-1"), eq("ACTIVE"), eq(1L), eq(false)))
                .thenReturn(ItemStatusService.Choices.of("task", "P1-T-1", "ACTIVE", 1L, List.of("COMPLETED"), null));
        when(transitions.rulesCheckStatus("task", "P1-T-1", "P1", null))
                .thenReturn(new RuleCheckStatus(true, 1L, List.of(new MissingRule("R-1", 1L, "Check"))));
        when(testCompletionWaivers.ofTarget(any(), any())).thenReturn(List.of());

        ProjectAttrDef testCasesDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, T0);
        ProjectAttrDef testGateDef = ProjectAttrDef.of(ProjectAttrDef.TEST_GATE, "게이트", "Gate",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 2, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, T0);
        ProjectAttributes enabledGateOn = new ProjectAttributes("P1", List.of(testCasesDef, testGateDef), List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_GATE, "Y")));
        ProjectAttributes enabledGateOff = new ProjectAttributes("P1", List.of(testCasesDef, testGateDef), List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_GATE, "N")));

        DetailScreens screens = TestBeans.assemble(DetailScreens.class, List.of(details, milestones, transitions,
                attachmentPanels, verifications, attributes, testScopes, mock(TestScopeDropRepository.class), testCases,
                testCompletionWaivers, testGate, milestoneRepo, mock(TestItemRepository.class), mock(SpecRepository.class),
                mock(TaskRepository.class), mock(RecordChecks.class), mock(ConsoleRetractionService.class),
                mock(EntityLookupRepository.class), mock(org.veridger.application.write.ConsoleTestService.class)));

        stubShown(testGate, Map.of());

        // 1. Empty selectors -> hasScope = false, completion still blocked by the gate, and task ruleCheckCompletion == COMPLETED
        when(attributes.of("P1")).thenReturn(enabledGateOn);
        when(testScopes.links(any(), any())).thenReturn(List.of());
        PageModel emptyScopePage = screens.task("P1-T-1");
        assertThat(emptyScopePage.attributes().get("ruleCheckCompletion")).isEqualTo(TaskState.COMPLETED.name());
        TestsCards.TestsCardView emptyCard = (TestsCards.TestsCardView) Objects.requireNonNull(
                emptyScopePage.attributes().get("testsCard"));
        assertThat(emptyCard.hasScope()).isFalse();
        assertThat(emptyCard.blocks()).isTrue();

        // 2. Non-empty selectors with empty members and missing milestone lookup -> falls back to milestoneId, blocks = gateEnabled
        TestScopeRepository.Link sel = new TestScopeRepository.Link(
                "P1", "TASK", "P1-T-1", 1, "m-1", TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT", null, null, null, null,
                        "claude:s1", T0);
        when(testScopes.links(any(), any())).thenReturn(List.of(sel));
        when(milestoneRepo.findById("P1", "m-1")).thenReturn(Optional.empty());
        TestsCards.TestsCardView noMembersCard = (TestsCards.TestsCardView) Objects.requireNonNull(
                screens.task("P1-T-1").attributes().get("testsCard"));
        assertThat(noMembersCard.milestoneId()).isEqualTo("m-1");
        assertThat(noMembersCard.milestoneName()).isEqualTo("m-1");
        assertThat(noMembersCard.members()).isZero();
        assertThat(noMembersCard.blocks()).isTrue();

        // 3. more unmet cases than the page holds + 1 satisfied case + missing case fallback
        when(milestoneRepo.findById("P1", "m-1")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("m-1", "v1.0", null, MilestoneStatus.ACTIVE, 1L, 0L)));
        Map<String, TestStanding> overflow = new LinkedHashMap<>();
        overflow.put("P1-TC-UNIT-0000", TestStanding.MET);
        for (int i = 1; i <= 30; i++) {
            overflow.put(String.format("P1-TC-UNIT-%04d", i), TestStanding.FAIL);
        }
        stubShown(testGate, overflow);
        when(testCases.titlesOfProject(eq("P1"), any()))
                .thenReturn(Map.of("P1-TC-UNIT-0001", "Title P1-TC-UNIT-0001"));
        TestsCards.TestsCardView overflowCard = (TestsCards.TestsCardView) Objects.requireNonNull(
                screens.task("P1-T-1").attributes().get("testsCard"));
        assertThat(overflowCard.milestoneName()).isEqualTo("v1.0");
        assertThat(overflowCard.unmet()).isEqualTo(30);
        assertThat(overflowCard.unmetCases()).hasSize(25);
        assertThat(overflowCard.unmetCases().get(0).title()).isEqualTo("Title P1-TC-UNIT-0001");
        assertThat(overflowCard.unmetCases().get(1).title()).isEqualTo("P1-TC-UNIT-0002");
        assertThat(overflowCard.metCases()).extracting(TestsCards.ScopeCaseView::caseId).containsExactly("P1-TC-UNIT-0000");
        assertThat(overflowCard.blocks()).isTrue();

        // 4. All satisfied cases with gate off -> unmetCases empty, blocks false
        when(attributes.of("P1")).thenReturn(enabledGateOff);
        stubShown(testGate, Map.of("c0", TestStanding.MET));
        TestsCards.TestsCardView metCard = (TestsCards.TestsCardView) Objects.requireNonNull(
                screens.task("P1-T-1").attributes().get("testsCard"));
        assertThat(metCard.unmetCases()).isEmpty();
        assertThat(metCard.blocks()).isFalse();
    }

    /** The gate shows these standings, its status counts them as the gate does, and no case was asked back. */
    private static void stubShown(TestGate testGate, Map<String, TestStanding> standings) {
        when(testGate.shown(eq(HistoryEntity.TASK), eq("P1-T-1"), eq(ProjectId.of("P1")), anyBoolean(), any())).thenReturn(
                new TestGate.Shown(new TestGate.Status(true, "m-1", TestTally.of(standings.values()), List.of(), List.of(),
                        List.of(), false, false), standings, Map.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8410")
    @Test
    @DisplayName("the tests card of a specification shows the waived completions of the specification, as the card of an issue or a task "
            + "does")
    void theCardOfASpecificationShowsItsWaivedCompletions() {
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestScopeRepository testScopes = mock(TestScopeRepository.class);
        TestCompletionWaiverRepository waivers = mock(TestCompletionWaiverRepository.class);
        ProjectAttrDef testCasesDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, T0);
        when(attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(testCasesDef),
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"))));
        when(testScopes.links(any(), any())).thenReturn(List.of());
        when(waivers.ofTarget(DeliverableTarget.SPEC, "P1-S-1")).thenReturn(List.of(new TestCompletionWaiverRepository.Waiver(7L,
                "P1", DeliverableTarget.SPEC, "P1-S-1", "COMPLETED", "m-1", 3, 1, 1, 0, 0, 0, "items checked by hand", "claude:s1", T0)));
        TestsCards cards = TestBeans.assemble(TestsCards.class, List.of(attributes, testScopes,
                mock(TestScopeDropRepository.class), mock(TestCaseRepository.class), waivers, mock(TestGate.class),
                mock(MilestoneRepository.class), mock(TestItemRepository.class), mock(SpecRepository.class),
                mock(TaskRepository.class), mock(RecordChecks.class)));

        TestsCards.TestsCardView card = Objects.requireNonNull(cards.of(HistoryEntity.SPEC, "P1-S-1", "P1"));

        assertThat(card.completionWaivers()).containsExactly(
                new TestsCards.TestCompletionWaiverView(7L, "COMPLETED", 3, 2, "items checked by hand", "claude:s1", T0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6006")
    @Test
    @DisplayName("ProjectScreens covers AttributeField controls, inputs parsing edge cases, 5-arg constructor, and inactive definitions")
    void projectScreensCoversControlsInputsAndInactiveDefs() {
        ProjectAttrDef intDef = ProjectAttrDef.of("rank", "순위", "Rank", AttributeFormat.INTEGER, null,
                false, false, false, false, 1, "1", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, T0);
        ProjectAttrDef dateDef = ProjectAttrDef.of("due", "기한", "Due", AttributeFormat.DATE, null,
                false, false, false, false, 1, null, null, 2, CodeState.ACTIVE, 1L, AuthorId.OWNER, T0);
        ProjectAttrDef retiredDef = ProjectAttrDef.of("old_attr", "구속성", "Old", AttributeFormat.TEXT, null,
                false, false, false, false, 1, null, null, 3, CodeState.INACTIVE, 1L, AuthorId.OWNER, T0);
        assertThat(new ProjectScreens.AttributeField(intDef, List.of(), List.of()).control()).isEqualTo("number");
        assertThat(new ProjectScreens.AttributeField(dateDef, List.of(), List.of()).control()).isEqualTo("date");

        // inputs() with blank and duplicate names, a name without values, and an empty main array
        Map<String, String[]> params = new LinkedHashMap<>();
        params.put(ProjectScreens.NAMES_PARAM, new String[] {"  ", "kind", " kind ", "note"});
        params.put(ProjectScreens.VALUE_PARAM + "kind", new String[] {"WEB"});
        params.put(ProjectScreens.MAIN_PARAM + "kind", new String[0]);
        List<ProjectAttrInput> inputs = ProjectScreens.inputs(params);
        assertThat(inputs).hasSize(2);
        assertThat(inputs.get(0).attr()).isEqualTo("kind");
        assertThat(inputs.get(0).main()).isNull();
        assertThat(inputs.get(1).attr()).isEqualTo("note");
        assertThat(inputs.get(1).values()).isEmpty();

        // inactive attribute definition skipped + typedMain null/non-null
        ChoiceLists choices = mock(ChoiceLists.class);
        ProjectService projects = mock(ProjectService.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        CommonCodeService codes = mock(CommonCodeService.class);
        when(choices.projects()).thenReturn(List.of());
        when(projects.projectsWithoutVerification()).thenReturn(Set.of());
        when(attributes.definitions()).thenReturn(List.of(intDef, retiredDef));
        when(attributes.all(any())).thenReturn(Map.of());

        ProjectScreens screens = TestBeans.assemble(ProjectScreens.class, List.of(choices, projects, attributes, codes,
                JsonMapper.builder().build(), mock(WorkRuleReadService.class)));
        PageModel page = screens.page();
        List<?> fields = (List<?>) page.attributes().get("attributeFields");
        assertThat(fields).hasSize(1);

        // Trigger failure callback on edit with typed attributes having both null and non-null main
        ProjectService.EditCommand editCmd = new ProjectService.EditCommand(
                "P1", "Name", "Title", true, 1L,
                List.of(new ProjectAttrInput("kind", List.of("WEB"), "WEB"),
                        new ProjectAttrInput("note", List.of("hi"), null)));
        screens.edit(editCmd, OwnerIdentity.of("token:owner"), supplier -> {
            PageModel failureModel = supplier.get();
            assertThat(failureModel.attributes()).containsKey("typedAttrMain");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6007")
    @Test
    @DisplayName("The verification list selects the project that was asked for, and the first active one when none was; a project that "
            + "does not exist stays unselected")
    void verificationListSelectsTheProjectAskedFor() {
        ChoiceLists choices = mock(ChoiceLists.class);
        VerificationReadService verifications = mock(VerificationReadService.class);
        when(verifications.list(any(), any(), any())).thenReturn(new VerificationReadService.ListPage(List.of(), false, null, 0, 0, 0, 0));
        VerificationScreens screens = new VerificationScreens(choices, verifications,
                mock(AttachmentPanels.class), mock(ConsoleRetractionService.class), FIXED_CLOCK);

        when(choices.projects()).thenReturn(List.of());
        assertThat(choiceFor(screens, "   ").selected()).isNull();

        when(choices.projects()).thenReturn(List.of(
                ProjectView.of("P1", "P1", "One", "One", true, 1L, false, Map.of(), true, true),
                ProjectView.of("P2", "P2", "Two", "Two", true, 1L, false, Map.of(), false, false)));
        assertThat(choiceFor(screens, null).selected()).isEqualTo("P1");
        assertThat(Objects.requireNonNull(choiceFor(screens, "P2").selectedProject()).id()).isEqualTo("P2");
        assertThat(choiceFor(screens, "MISSING").selectedProject()).isNull();
    }

    private static ChoiceLists.ProjectChoice choiceFor(VerificationScreens screens, @Nullable String project) {
        return screens.verifications(new VerificationScreens.VerificationRequest(project, null, null, null, null, 20, null,
                "all", null, false)).choice();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7594")
    @Test
    @DisplayName("the page of a milestone has the tabs of tests only where the project keeps tests, reads the rules before a release, "
            + "and says how many linked tests are not met")
    void milestonePageFollowsTheTestsOfTheProjectAndReadsReleaseRules() {
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestStandings testStandings = mock(TestStandings.class);
        TestRunScreens runScreens = mock(TestRunScreens.class);
        WorkRuleReadService workRules = mock(WorkRuleReadService.class);
        RecordChecks recordChecks = mock(RecordChecks.class);
        when(choices.projectName("P1")).thenReturn("Project 1");
        when(milestones.listing(eq("P1"), any())).thenReturn(new MilestoneService.Listing(
                List.of(new MilestoneService.Milestone("m-1", "v1", "desc", MilestoneStatus.ACTIVE, 1L)),
                List.of(MilestoneService.Readiness.of("m-1", "v1", "desc", MilestoneStatus.ACTIVE, 2, 5, 0, 0, 1, 1,
                        MilestoneReadinessState.BLOCKED, 1L)), Map.of()));
        when(milestones.items(eq("P1"), eq("m-1"), any(), eq(MilestoneItemView.OPEN), eq(null), eq(0L), anyInt()))
                .thenReturn(new MilestoneService.MilestoneItems(List.of(), 0));
        MilestoneWorkspaceScreens screens = TestBeans.assemble(MilestoneWorkspaceScreens.class, List.of(choices, milestones,
                attributes, testStandings, mock(TestScopeDropRepository.class), runScreens, workRules,
                mock(PurposeChecks.class), recordChecks, mock(org.veridger.application.tests.MilestoneItemTests.class),
                mock(org.veridger.application.write.ConsoleTestService.class)));

        // a project without tests has no tab of them: an address of one shows the issues
        when(attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(), List.of()));
        PageModel withoutTests = screens.page(testCasesPage());
        assertThat(withoutTests.attributes()).containsEntry("kind", "issue").containsEntry("tabs", List.of(
                new MilestoneWorkspaceScreens.TabView("issue", 5), new MilestoneWorkspaceScreens.TabView("task", 1),
                new MilestoneWorkspaceScreens.TabView("spec", 0))).containsEntry("beforeReleaseRules", List.of());
        verify(workRules).beforeReleaseChecklist("P1");

        ProjectAttrDef testCasesDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, T0);
        when(attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(testCasesDef), List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"))));
        when(testStandings.milestoneCounts("P1", "m-1")).thenReturn(new TestStandings.MilestoneCounts(15, 3, 11, 1));
        when(testStandings.milestoneCases(eq("P1"), eq("m-1"), eq(MilestoneCaseView.UNMET), eq(null), eq(""), anyInt(),
                eq(false)))
                .thenReturn(new TestStandings.MilestoneCasePage(List.of(), null));
        Map<RecordChecks.Standing, Integer> counts = Map.of(RecordChecks.Standing.NO_CASE, 1);
        when(recordChecks.milestoneCounts(eq("P1"), eq("m-1"), any())).thenReturn(Map.of(HistoryEntity.TASK, counts));
        PageModel withTests = screens.page(testCasesPage());
        assertThat(withTests.attributes()).containsEntry("kind", "test_case").containsEntry("total", 12L)
                .containsEntry("tests", new MilestoneCasesTab.MilestoneTestsView(true, false, false, 15, 3, 11, 1, 12))
                .containsEntry("recordCoverage", new MilestoneReleaseChecks.RecordCounts(
                        List.of(new MilestoneReleaseChecks.KindCounts(HistoryEntity.TASK, counts))));

        // what the verdict of the milestone has read of its records is shown without reading it again
        Map<RecordChecks.Standing, Integer> read = Map.of(RecordChecks.Standing.CONFIRMED, 2);
        when(milestones.listing(eq("P1"), any())).thenReturn(new MilestoneService.Listing(
                List.of(new MilestoneService.Milestone("m-1", "v1", "desc", MilestoneStatus.ACTIVE, 1L)),
                List.of(MilestoneService.Readiness.of("m-1", "v1", "desc", MilestoneStatus.ACTIVE, 0, 2, 0, 0, 0, 0,
                        MilestoneReadinessState.READY_TO_CLOSE, 1L)),
                Map.of("m-1", new RecordChecks.Coverage("P1", "m-1",
                        List.of(new RecordChecks.OfKind(HistoryEntity.ISSUE, List.of(), read, List.of()))))));
        assertThat(screens.page(testCasesPage()).attributes()).containsEntry("recordCoverage",
                new MilestoneReleaseChecks.RecordCounts(
                        List.of(new MilestoneReleaseChecks.KindCounts(HistoryEntity.ISSUE, read))));
        verify(recordChecks).milestoneCounts(eq("P1"), eq("m-1"), any());
    }

    private static MilestoneWorkspaceScreens.WorkspaceRequest testCasesPage() {
        return new MilestoneWorkspaceScreens.WorkspaceRequest("P1", "m-1", "test_case", null, null, null, null, null, 25);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6008")
    @Test
    @DisplayName("ItemStatusService, ProjectService, and CommonCodeService cover remaining convenience and branch paths")
    void itemStatusProjectAndCommonCodeServiceBoundaries() {
        // ItemStatusService
        ItemStatusService.Choices c8 = ItemStatusService.Choices.of(
                "issue", "P1-I-1", "OPEN", 1L, List.of("RESOLVED"), null, "RESOLVED", "NONE");
        assertThat(c8.testsBlocked()).isFalse();
        assertThat(c8.withTests(null, true, 1, 2, "m-1")).isSameAs(c8);
        assertThat(c8.withTests("RESOLVED", false, 1, 2, "m-1")).isSameAs(c8);
        assertThat(c8.withTests("VERIFIED", true, 1, 2, "m-1")).isSameAs(c8);
        ItemStatusService.Choices blocked = c8.withTests("RESOLVED", true, 1, 2, "m-1");
        assertThat(blocked.testsBlocked()).isTrue();
        assertThat(blocked.testsMilestoneId()).isEqualTo("m-1");

        ConsoleTransitionService consoleTransitions = mock(ConsoleTransitionService.class);
        ItemStatusService itemStatus = TestBeans.assemble(ItemStatusService.class, List.of(consoleTransitions));
        OwnerIdentity owner = OwnerIdentity.of("token:owner");
        itemStatus.change(owner, "op-1", "issue", "P1-I-1", 1L, "RESOLVED", "done", "waive-v");
        verify(consoleTransitions).change(owner, "op-1", "issue", "P1-I-1", 1L, "RESOLVED", "done", "waive-v", null, null);
        MissingRule passed = new MissingRule("P1-R-0001", 1L, "Check tests");
        TransitionResult moved = TransitionResult.of(WriteStatus.COMMITTED, "issue", "P1-I-1", "OPEN", "RESOLVED", 2L, 9L,
                "user:owner", "owner", null);
        when(consoleTransitions.change(owner, "op-2", "issue", "P1-I-1", 1L, "RESOLVED", "done", null, null, "accepted"))
                .thenReturn(new ConsoleTransitionService.Moved(moved, List.of(passed)));
        assertThat(itemStatus.changeWithRuleWarning(owner, "op-2", "issue", "P1-I-1", 1L, "RESOLVED", "done", null, null, "accepted"))
                .containsExactly(passed);

        // ProjectService: values-only edit (fields == false, values == true), fields+values, fields-only, and no-op
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        ProjectAttributeService attrService = mock(ProjectAttributeService.class);
        WorkRuleEnforcementPolicy rulesPolicy = mock(WorkRuleEnforcementPolicy.class);
        ProjectService projectService = TestBeans.assemble(ProjectService.class, List.of(projectRepo, mock(ProjectPinner.class),
                audit, mock(VerificationRepository.class), attrService, rulesPolicy, mock(WorkRuleSetService.class),
                mock(org.veridger.database.repository.DefaultProjectRepository.class)));

        Project current = new Project(ProjectId.of("P1"), ProjectCode.of("P1"), "Desc", "Name", 0, 0, 0, 1, 1L,
                AuthorId.OWNER);
        when(projectRepo.findById(ProjectId.of("P1"))).thenReturn(Optional.of(current));
        when(projectRepo.touch(ProjectId.of("P1"), 1L)).thenReturn(true);
        when(projectRepo.edit(eq(ProjectId.of("P1")), any(), any(), anyInt(), eq(1L))).thenReturn(true);

        ProjectAttributeService.ValuesPlan changingPlan = mock(ProjectAttributeService.ValuesPlan.class);
        when(changingPlan.changes()).thenReturn(true);
        when(changingPlan.details()).thenReturn(List.of("kind=WEB"));
        when(attrService.plan(eq("P1"), any(), anyBoolean())).thenReturn(changingPlan);
        when(attrService.plannedRulesEnforce(changingPlan)).thenReturn(Optional.empty());

        // values-only change -> calls projects.touch and logs plan.details()
        projectService.edit(new ProjectService.EditCommand("P1", "Name", "Desc", true, 1L,
                List.of(new ProjectAttrInput("kind", List.of("WEB"), null))), owner);
        verify(projectRepo).touch(ProjectId.of("P1"), 1L);
        verify(audit).record(owner, OwnerAction.PROJECT_EDITED, "P1", "kind=WEB");

        // active-only change (fields=true, values=false)
        ProjectAttributeService.ValuesPlan unchangedPlan = mock(ProjectAttributeService.ValuesPlan.class);
        when(unchangedPlan.changes()).thenReturn(false);
        when(attrService.plan(eq("P1"), any(), anyBoolean())).thenReturn(unchangedPlan);
        projectService.edit(new ProjectService.EditCommand("P1", "Name", "Desc", false, 1L, List.of()), owner);
        verify(projectRepo).edit(ProjectId.of("P1"), "Name", "Desc", 0, 1L);

        // fields + values both changed
        when(attrService.plan(eq("P1"), any(), anyBoolean())).thenReturn(changingPlan);
        projectService.edit(new ProjectService.EditCommand("P1", "NewName", "Desc", true, 1L,
                List.of(new ProjectAttrInput("kind", List.of("WEB"), null))), owner);
        verify(audit).record(owner, OwnerAction.PROJECT_EDITED, "P1",
                "name=\"NewName\", description=\"Desc\", active=true, kind=WEB");

        // CommonCodeService: closed group (RULES_ENFORCEMENT) allows updating an existing code while keeping state ACTIVE
        CommonCodeRepository codeRepo = mock(CommonCodeRepository.class);
        CodeRevisionRepository revRepo = mock(CodeRevisionRepository.class);
        LinkRepository linkRepo = mock(LinkRepository.class);
        CommonCode existingClosed = new CommonCode(CodeGroup.RULES_ENFORCEMENT, CodeValue.of("NONE"), "없음", "None",
                null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        when(codeRepo.findVersioned(CodeGroup.RULES_ENFORCEMENT, CodeValue.of("NONE")))
                .thenReturn(Optional.of(new VersionedCode(existingClosed, 1L)));
        when(revRepo.current()).thenReturn(5L);

        CommonCodeService codeService = TestBeans.assemble(CommonCodeService.class, List.of(codeRepo, revRepo, audit, linkRepo,
                mock(ProjectAttrRepository.class)));
        CommonCodeService.CodeResult sameClosed = codeService.set(new CommonCodeService.CodeCommand(
                "RULES_ENFORCEMENT", "NONE", "없음", "None", null, null, 1, "ACTIVE", null, null), owner);
        assertThat(sameClosed.revision()).isEqualTo(5L);
        assertThatThrownBy(() -> codeService.set(new CommonCodeService.CodeCommand(
                "RULES_ENFORCEMENT", "NONE", "없음", "None", null, null, 1, "INACTIVE", null, null), owner))
                .satisfies(refusal("state", ValidationReason.CLOSED_CODE_GROUP, "RULES_ENFORCEMENT"));
    }
}
