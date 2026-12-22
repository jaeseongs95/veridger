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
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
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
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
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
class AdminScreensAndServicesBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(T0, ZoneOffset.UTC);

    @Test
    @DisplayName("DetailScreens covers task ruleCheckCompletion, empty/no-members/overflow/all-met testsCard branches")
    void detailScreensCoversAllTestsCardAndRuleWarningBranches() {
        DetailService details = mock(DetailService.class);
        MilestoneService milestones = mock(MilestoneService.class);
        ItemStatusService transitions = mock(ItemStatusService.class);
        PageSessions pageSessions = mock(PageSessions.class);
        AttachmentPanels attachmentPanels = mock(AttachmentPanels.class);
        VerificationReadService verifications = mock(VerificationReadService.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestScopeRepository testScopes = mock(TestScopeRepository.class);
        TestCaseRepository testCases = mock(TestCaseRepository.class);
        TestStandings testStandings = mock(TestStandings.class);
        TestCompletionWaiverRepository testCompletionWaivers = mock(TestCompletionWaiverRepository.class);
        TestGate testGate = mock(TestGate.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);

        DetailService.TaskDetail taskDetail = new DetailService.TaskDetail(
                "P1-T-1", "P1", "Task 1", "", "", null, null, "ACTIVE", null, 1L, T0, T0, "claude:s1", null,
                List.of(), List.of(), List.of(), List.of(), List.of());
        when(details.task("P1-T-1")).thenReturn(taskDetail);
        when(milestones.list("P1", true)).thenReturn(List.of());
        when(pageSessions.of(any())).thenReturn(List.of());
        when(attachmentPanels.downloadableFilesByAttachment(any())).thenReturn(Map.of());
        when(verifications.forTarget(eq(HistoryEntity.TASK), eq("P1-T-1"), eq("P1"), anyInt()))
                .thenReturn(new VerificationReadService.ForTarget(false, true, "NONE", null, List.of(), 0L, List.of()));
        when(transitions.choices(eq("task"), eq("P1-T-1"), eq("ACTIVE"), eq(1L), eq(false)))
                .thenReturn(new ItemStatusService.Choices("task", "P1-T-1", "ACTIVE", 1L, List.of("COMPLETED"), null));
        when(transitions.rulesCheckStatus("task", "P1-T-1"))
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

        DetailScreens screens = new DetailScreens(details, milestones, transitions, pageSessions, attachmentPanels,
                verifications, attributes, testScopes, testCases, testStandings, testCompletionWaivers, testGate,
                milestoneRepo);

        // 1. Empty selectors -> hasScope = false, completion still blocked by the gate, and task ruleCheckCompletion == COMPLETED
        when(attributes.of("P1")).thenReturn(enabledGateOn);
        when(testScopes.selectors(any())).thenReturn(List.of());
        PageModel emptyScopePage = screens.task("P1-T-1");
        assertThat(emptyScopePage.attributes().get("ruleCheckCompletion")).isEqualTo(TaskState.COMPLETED.name());
        DetailScreens.TestsCardView emptyCard = (DetailScreens.TestsCardView) Objects.requireNonNull(
                emptyScopePage.attributes().get("testsCard"));
        assertThat(emptyCard.hasScope()).isFalse();
        assertThat(emptyCard.blocks()).isTrue();

        // 2. Non-empty selectors with empty members and missing milestone lookup -> falls back to milestoneId, blocks = gateEnabled
        TestScopeRepository.Selector sel = new TestScopeRepository.Selector(
                "P1", "TASK", "P1-T-1", 1, "m-1", TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "*", "claude:s1", T0);
        when(testScopes.selectors(any())).thenReturn(List.of(sel));
        when(milestoneRepo.findById("P1", "m-1")).thenReturn(Optional.empty());
        when(testScopes.members(any())).thenReturn(Set.of());
        DetailScreens.TestsCardView noMembersCard = (DetailScreens.TestsCardView) Objects.requireNonNull(
                screens.task("P1-T-1").attributes().get("testsCard"));
        assertThat(noMembersCard.milestoneId()).isEqualTo("m-1");
        assertThat(noMembersCard.milestoneName()).isEqualTo("m-1");
        assertThat(noMembersCard.members()).isZero();
        assertThat(noMembersCard.blocks()).isTrue();

        // 3. >5 unmet cases + 1 satisfied case + returnedAt present + missing case fallback -> hasMoreUnmet = true
        when(milestoneRepo.findById("P1", "m-1")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("m-1", "v1.0", null, MilestoneStatus.ACTIVE, 1L)));
        Map<String, TestStanding> overflow = new LinkedHashMap<>();
        overflow.put("c0", TestStanding.MET);
        for (int i = 1; i <= 7; i++) {
            overflow.put("c" + i, TestStanding.FAIL);
        }
        when(testScopes.members(any())).thenReturn(overflow.keySet());
        when(testGate.returnedAt(HistoryEntity.TASK, "P1-T-1")).thenReturn(Optional.of(T0));
        when(testStandings.ofScope(eq("P1"), eq("m-1"), any(), eq(T0))).thenReturn(overflow);
        when(testCases.cases(any())).thenReturn(Map.of(
                "c1", new TestCaseRepository.Case("c1", "P1", "UNIT", 1L, 1L, "Case 1", "Verify case 1",
                        null, null, null, TestCasePriority.P2, "key.one", "a".repeat(64), "key.one", "junit",
                        null, null, null, TestCaseState.ACTIVE, 1L, "claude:s1", T0, "claude:s1", T0)));
        DetailScreens.TestsCardView overflowCard = (DetailScreens.TestsCardView) Objects.requireNonNull(
                screens.task("P1-T-1").attributes().get("testsCard"));
        assertThat(overflowCard.milestoneName()).isEqualTo("v1.0");
        assertThat(overflowCard.hasMoreUnmet()).isTrue();
        assertThat(overflowCard.unmetPreview()).hasSize(5);
        assertThat(overflowCard.unmetPreview().get(0).title()).isEqualTo("Case 1");
        assertThat(overflowCard.unmetPreview().get(0).testRef()).isEqualTo("key.one");
        assertThat(overflowCard.unmetPreview().get(1).title()).isEqualTo("c2");
        assertThat(overflowCard.unmetPreview().get(1).testRef()).isNull();
        assertThat(overflowCard.blocks()).isTrue();

        // 4. All satisfied cases with gate off -> unmetPreview empty, blocks false
        when(attributes.of("P1")).thenReturn(enabledGateOff);
        when(testGate.returnedAt(HistoryEntity.TASK, "P1-T-1")).thenReturn(Optional.empty());
        when(testStandings.ofScope(eq("P1"), eq("m-1"), any(), eq(null))).thenReturn(Map.of("c0", TestStanding.MET));
        DetailScreens.TestsCardView metCard = (DetailScreens.TestsCardView) Objects.requireNonNull(
                screens.task("P1-T-1").attributes().get("testsCard"));
        assertThat(metCard.unmetPreview()).isEmpty();
        assertThat(metCard.blocks()).isFalse();
    }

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

        // inputs() with null, blank, duplicate names, null values, and empty main array
        Map<String, String[]> params = new LinkedHashMap<>();
        params.put(ProjectScreens.NAMES_PARAM, new String[] {null, "  ", "kind", " kind ", "note"});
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

        ProjectScreens screens = new ProjectScreens(choices, projects, attributes, codes, JsonMapper.builder().build(),
                mock(WorkRuleReadService.class));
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

    @Test
    @DisplayName("VerificationScreens covers blank/null/explicit project selections, testsEnabled combinations, and empty projects")
    void verificationScreensCoversProjectAndTestsTabCombinations() {
        ChoiceLists choices = mock(ChoiceLists.class);
        VerificationReadService verifications = mock(VerificationReadService.class);
        PageSessions pageSessions = mock(PageSessions.class);
        AttachmentPanels attachmentPanels = mock(AttachmentPanels.class);
        when(verifications.list(any())).thenReturn(new VerificationReadService.ListPage(List.of(), false, null, 0, 0, 0, 0));
        when(pageSessions.of(any())).thenReturn(List.of());

        VerificationScreens screens = new VerificationScreens(choices, verifications, pageSessions, attachmentPanels,
                mock(ConsoleRetractionService.class), FIXED_CLOCK);

        ProjectView enabledProj = new ProjectView("P1", "P1", "One", "One", true, 1L, true, Map.of(), true, true);
        ProjectView disabledProj = new ProjectView("P2", "P2", "Two", "Two", true, 1L, true, Map.of(), false, false);

        // 1. Blank project + empty project list -> testsDisabledNotice = false, showTestTabs = false
        when(choices.projects()).thenReturn(List.of());
        var emptyScreen = screens.verifications(new VerificationScreens.VerificationRequest(
                "   ", null, null, null, null, 20, null, null, null, false));
        assertThat(emptyScreen.data().get("showTestTabs")).isEqualTo(false);
        assertThat(emptyScreen.data().get("testsDisabledNotice")).isEqualTo(false);

        // 2. Null project + one enabled project -> showTestTabs = true, testsNavProject = "P1"
        when(choices.projects()).thenReturn(List.of(disabledProj, enabledProj));
        var anyEnabled = screens.verifications(new VerificationScreens.VerificationRequest(
                null, null, null, null, null, 20, null, "all", null, false));
        assertThat(anyEnabled.data().get("showTestTabs")).isEqualTo(true);
        assertThat(anyEnabled.data().get("testsNavProject")).isEqualTo("P1");
        assertThat(anyEnabled.data().get("testsDisabledNotice")).isEqualTo(false);

        // 3. Null project + only disabled project -> showTestTabs = false, testsDisabledNotice = true
        when(choices.projects()).thenReturn(List.of(disabledProj));
        var onlyDisabled = screens.verifications(new VerificationScreens.VerificationRequest(
                null, null, null, null, null, 20, null, "all", null, false));
        assertThat(onlyDisabled.data().get("showTestTabs")).isEqualTo(false);
        assertThat(onlyDisabled.data().get("testsDisabledNotice")).isEqualTo(true);

        // 4. Explicit project: enabled, disabled, and missing
        when(choices.projects()).thenReturn(List.of(enabledProj, disabledProj));
        var explicitEnabled = screens.verifications(new VerificationScreens.VerificationRequest(
                "P1", null, null, null, null, 20, null, "all", null, false));
        assertThat(explicitEnabled.data().get("showTestTabs")).isEqualTo(true);
        assertThat(explicitEnabled.data().get("testsNavProject")).isEqualTo("P1");

        var explicitDisabled = screens.verifications(new VerificationScreens.VerificationRequest(
                "P2", null, null, null, null, 20, null, "all", null, false));
        assertThat(explicitDisabled.data().get("showTestTabs")).isEqualTo(false);
        assertThat(explicitDisabled.data().get("testsDisabledNotice")).isEqualTo(true);

        var explicitMissing = screens.verifications(new VerificationScreens.VerificationRequest(
                "MISSING", null, null, null, null, 20, null, "all", null, false));
        assertThat(explicitMissing.data().get("showTestTabs")).isEqualTo(false);
        assertThat(explicitMissing.data().get("testsDisabledNotice")).isEqualTo(true);
    }

    @Test
    @DisplayName("MilestoneScreens reads the before-release rules of the project, and covers default disabled attributes, "
            + "empty summary, and unmet preview truncation")
    void milestoneScreensReadsReleaseRulesAndCoversDefaultAttrsAndUnmetPreviewOverflow() {
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestStandings testStandings = mock(TestStandings.class);
        WorkRuleReadService workRules = mock(WorkRuleReadService.class);

        when(choices.projectName("P1")).thenReturn("Project 1");
        when(milestones.items(eq("P1"), eq("m-1"), eq(HistoryEntity.TASK), eq(null), anyInt()))
                .thenReturn(new MilestoneService.MilestoneItems(
                        new MilestoneService.Milestone("m-1", "v1", "desc", MilestoneStatus.ACTIVE, 1L),
                        List.of(), null));
        when(milestones.readiness("P1", true)).thenReturn(List.of());

        MilestoneScreens screens = new MilestoneScreens(choices, milestones, attributes, testStandings, workRules);
        when(attributes.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(), List.of()));
        PageModel noAttrsPage = screens.workspace("P1", "m-1", HistoryEntity.TASK, null);
        assertThat(noAttrsPage.attributes().get("beforeReleaseRules")).isEqualTo(List.of());
        verify(workRules).beforeReleaseChecklist("P1");
        MilestoneScreens.MilestoneTestsView disabledView =
                (MilestoneScreens.MilestoneTestsView) Objects.requireNonNull(
                        noAttrsPage.attributes().get("milestoneTests"));
        assertThat(disabledView.enabled()).isFalse();

        // With testsEnabled = true and empty summary -> hasCases = false
        ProjectAttrDef testCasesDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, T0);
        ProjectAttributes enabled = new ProjectAttributes("P1", List.of(testCasesDef), List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y")));
        when(attributes.of("P1")).thenReturn(enabled);
        when(testStandings.milestoneCoverage("P1", "m-1", 10)).thenReturn(
                new TestStandings.MilestoneCoverage(false, 0, 0, 0, 0, 0, 0, List.of(), false));
        MilestoneScreens.MilestoneTestsView noCasesView = (MilestoneScreens.MilestoneTestsView) Objects.requireNonNull(
                screens.workspace("P1", "m-1", HistoryEntity.TASK, null).attributes().get("milestoneTests"));
        assertThat(noCasesView.enabled()).isTrue();
        assertThat(noCasesView.hasCases()).isFalse();

        // With testsEnabled = true, summary with members > 0, and >10 unmet cases -> exact counts, hasMoreUnmet = true, preview capped at 10
        List<TestStandings.UnmetCase> ten = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            ten.add(new TestStandings.UnmetCase("c" + i, "UNIT", "Case " + i, "k" + i, TestStanding.FAIL));
        }
        when(testStandings.milestoneCoverage("P1", "m-1", 10)).thenReturn(
                new TestStandings.MilestoneCoverage(true, 15, 2, 11, 1, 1, 12, ten, true));
        PageModel overflowPage = screens.workspace("P1", "m-1", HistoryEntity.TASK, null);
        MilestoneScreens.MilestoneTestsView overflowView =
                (MilestoneScreens.MilestoneTestsView) Objects.requireNonNull(
                        overflowPage.attributes().get("milestoneTests"));
        assertThat(overflowView.hasCases()).isTrue();
        assertThat(overflowView.members()).isEqualTo(15);
        assertThat(overflowView.met()).isEqualTo(2);
        assertThat(overflowView.failed()).isEqualTo(11);
        assertThat(overflowView.notRun()).isEqualTo(1);
        assertThat(overflowView.waived()).isEqualTo(1);
        assertThat(overflowView.unmet()).isEqualTo(12);
        assertThat(overflowView.hasMoreUnmet()).isTrue();
        assertThat(overflowView.unmetPreview()).hasSize(10);
    }

    @Test
    @DisplayName("ItemStatusService, ProjectService, and CommonCodeService cover remaining convenience and branch paths")
    void itemStatusProjectAndCommonCodeServiceBoundaries() {
        // ItemStatusService
        ItemStatusService.Choices c8 = new ItemStatusService.Choices(
                "issue", "P1-I-1", "OPEN", 1L, List.of("RESOLVED"), null, "RESOLVED", "NONE");
        assertThat(c8.testsBlocked()).isFalse();
        assertThat(c8.withTests(null, true, 1, 2, "m-1")).isSameAs(c8);
        assertThat(c8.withTests("RESOLVED", false, 1, 2, "m-1")).isSameAs(c8);
        assertThat(c8.withTests("VERIFIED", true, 1, 2, "m-1")).isSameAs(c8);
        ItemStatusService.Choices blocked = c8.withTests("RESOLVED", true, 1, 2, "m-1");
        assertThat(blocked.testsBlocked()).isTrue();
        assertThat(blocked.testsMilestoneId()).isEqualTo("m-1");

        ConsoleTransitionService consoleTransitions = mock(ConsoleTransitionService.class);
        when(consoleTransitions.rulesCheckStatus("issue", "P1-I-1"))
                .thenReturn(new RuleCheckStatus(false, 0L, List.of()));
        ItemStatusService itemStatus = new ItemStatusService(consoleTransitions);
        OwnerIdentity owner = OwnerIdentity.of("token:owner");
        itemStatus.change(owner, "op-1", "issue", "P1-I-1", 1L, "RESOLVED", "done", "waive-v");
        verify(consoleTransitions).change(owner, "op-1", "issue", "P1-I-1", 1L, "RESOLVED", "done", "waive-v", null);
        assertThat(itemStatus.changeWithRuleWarning(owner, "op-2", "issue", "P1-I-1", 1L, "RESOLVED", "done", null))
                .isEmpty();

        // ProjectService: values-only edit (fields == false, values == true), fields+values, fields-only, and no-op
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        ProjectAttributeService attrService = mock(ProjectAttributeService.class);
        WorkRuleEnforcementPolicy rulesPolicy = mock(WorkRuleEnforcementPolicy.class);
        ProjectService projectService = new ProjectService(projectRepo, mock(ProjectPinner.class), audit,
                mock(VerificationRepository.class), attrService, rulesPolicy, mock(WorkRuleSetService.class),
                mock(org.veridger.database.repository.DefaultProjectRepository.class));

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
                "name=NewName, description=Desc, active=true, kind=WEB");

        // CommonCodeService: closed group (RULES_ENFORCEMENT) allows updating an existing code while keeping state ACTIVE
        CommonCodeRepository codeRepo = mock(CommonCodeRepository.class);
        CodeRevisionRepository revRepo = mock(CodeRevisionRepository.class);
        LinkRepository linkRepo = mock(LinkRepository.class);
        CommonCode existingClosed = new CommonCode(CodeGroup.RULES_ENFORCEMENT, CodeValue.of("NONE"), "없음", "None",
                null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        when(codeRepo.findVersioned(CodeGroup.RULES_ENFORCEMENT, CodeValue.of("NONE")))
                .thenReturn(Optional.of(new VersionedCode(existingClosed, 1L)));
        when(revRepo.current()).thenReturn(5L);

        CommonCodeService codeService = new CommonCodeService(codeRepo, revRepo, audit, linkRepo,
                mock(ProjectAttrRepository.class));
        CommonCodeService.CodeResult sameClosed = codeService.set(new CommonCodeService.CodeCommand(
                "RULES_ENFORCEMENT", "NONE", "없음", "None", null, null, 1, "ACTIVE", null, null), owner);
        assertThat(sameClosed.revision()).isEqualTo(5L);
        assertThatThrownBy(() -> codeService.set(new CommonCodeService.CodeCommand(
                "RULES_ENFORCEMENT", "NONE", "없음", "None", null, null, 1, "INACTIVE", null, null), owner))
                .satisfies(refusal("state", ValidationReason.CLOSED_CODE_GROUP, "RULES_ENFORCEMENT"));
    }
}
