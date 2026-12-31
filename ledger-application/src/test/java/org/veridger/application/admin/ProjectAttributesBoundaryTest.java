// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.admin.ProjectAttributeService.ValuesPlan;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.support.TestBeans;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;

@VeridgerKind("UNIT")
class ProjectAttributesBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final OwnerIdentity OWNER = OwnerIdentity.of("admin");

    private static ProjectAttrDef flagDef(String name, String defaultVal) {
        return ProjectAttrDef.of(name, name, name, AttributeFormat.FLAG, null, false, false, false, true, 1,
                defaultVal, null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1346")
    @Test
    void projectAttributeServiceDefineCoversDuplicateNoOpSystemInUseShowWhenAndVersionConflict() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        WorkRuleEnforcementPolicy rulesPolicy = mock(WorkRuleEnforcementPolicy.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        TestStandings standings = mock(TestStandings.class);
        ProjectAttributeService service = TestBeans.assemble(ProjectAttributeService.class, List.of(attrs, projects,
                mock(ProjectPinner.class), codes, rulesPolicy, audit, standings, CLOCK));

        // 1. DuplicateKeyException on insert -> ConflictException(DUPLICATE_KEY).
        when(attrs.findDefinition("custom_text")).thenReturn(Optional.empty());
        doThrow(new DuplicateKeyException("dup")).when(attrs).insertDefinition(any());
        DefinitionCommand addCmd = new DefinitionCommand("custom_text", "설명", "Desc", "TEXT", null,
                null, null, null, null, "def", null, null, null, null);
        assertThatThrownBy(() -> service.define(addCmd, OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // 2. showWhen validation: missing target and non-FLAG target rejected; FLAG target accepted.
        when(attrs.findDefinition("missing_flag")).thenReturn(Optional.empty());
        DefinitionCommand badShowMissing = new DefinitionCommand("guarded", "가드", "Guarded", "TEXT", null,
                false, false, false, 1, null, "missing_flag", 10, "ACTIVE", null);
        assertThatThrownBy(() -> service.define(badShowMissing, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        ProjectAttrDef textTarget = ProjectAttrDef.of("txt_attr", "텍스트", "Text", AttributeFormat.TEXT, null,
                false, false, false, false, 1, null, null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(attrs.findDefinition("txt_attr")).thenReturn(Optional.of(textTarget));
        DefinitionCommand badShowNonFlag = new DefinitionCommand("guarded", "가드", "Guarded", "TEXT", null,
                false, false, false, 1, null, "txt_attr", 10, "ACTIVE", null);
        assertThatThrownBy(() -> service.define(badShowNonFlag, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        // 3. Existing definition unchanged -> returns current without updateDefinition.
        when(attrs.findDefinition("test_cases")).thenReturn(Optional.of(flagDef("test_cases", "N")));
        ProjectAttrDef existingCode = ProjectAttrDef.of("tags", "태그", "Tags", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, true, true, false, false, 5, "WEB", "test_cases", 20, CodeState.ACTIVE,
                3L, AuthorId.OWNER, NOW);
        when(attrs.findDefinition("tags")).thenReturn(Optional.of(existingCode));
        DefinitionCommand noopCmd = new DefinitionCommand("tags", null, null, "   ", "   ",
                null, null, null, null, null, null, null, "   ", 3L);
        assertThat(service.define(noopCmd, OWNER)).isEqualTo(existingCode);
        DefinitionCommand staleNoopCmd = new DefinitionCommand("tags", null, null, "   ", "   ",
                null, null, null, null, null, null, null, "   ", 2L);
        assertThatThrownBy(() -> service.define(staleNoopCmd, OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
        verify(attrs, never()).updateDefinition(any(), anyLong());

        // 4. Existing CODE definition inUse prevents changing type, codeGroup, or multi -> non-multi.
        when(attrs.inUse("tags")).thenReturn(true);
        DefinitionCommand changeType = new DefinitionCommand("tags", "태그", "Tags", "TEXT", null,
                false, false, false, 1, null, null, 20, "ACTIVE", 3L);
        assertThatThrownBy(() -> service.define(changeType, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        DefinitionCommand changeGroup = new DefinitionCommand("tags", "태그", "Tags", "CODE", "ISSUE_SEVERITY",
                true, true, false, 5, null, null, 20, "ACTIVE", 3L);
        assertThatThrownBy(() -> service.define(changeGroup, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        DefinitionCommand dropMulti = new DefinitionCommand("tags", "태그", "Tags", "CODE", "PROJECT_KIND",
                false, false, false, 1, null, null, 20, "ACTIVE", 3L);
        assertThatThrownBy(() -> service.define(dropMulti, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        // 5. System attribute form change rejected, while label change with optimistic lock miss throws VERSION_CONFLICT.
        ProjectAttrDef sysDef = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, true, false, true, 5, null, null, 1, CodeState.ACTIVE, 2L, AuthorId.OWNER, NOW);
        when(attrs.findDefinition("kind")).thenReturn(Optional.of(sysDef));
        DefinitionCommand mutateSysForm = new DefinitionCommand("kind", "유형", "Kind", "CODE", "PROJECT_KIND",
                true, false, false, 5, null, null, 1, "ACTIVE", 2L);
        assertThatThrownBy(() -> service.define(mutateSysForm, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.SYSTEM_ATTRIBUTE));

        when(attrs.updateDefinition(any(), eq(2L))).thenReturn(false);
        DefinitionCommand renameSys = new DefinitionCommand("kind", "새이름", "NewName", null, null,
                null, null, null, null, null, "test_cases", 2, "INACTIVE", 2L);
        assertThatThrownBy(() -> service.define(renameSys, OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // 6. Unused attribute toggling multi without maxCount uses DEFAULT_MULTI_MAX and succeeds with codeGroup + default.
        ProjectAttrDef singleCode = ProjectAttrDef.of("cat", "분류", "Cat", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                false, false, false, false, 1, "", null, 5, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(attrs.findDefinition("cat")).thenReturn(Optional.of(singleCode));
        when(attrs.inUse("cat")).thenReturn(false);
        when(attrs.updateDefinition(any(), eq(1L))).thenReturn(true);
        DefinitionCommand toMulti = new DefinitionCommand("cat", "분류2", "Cat2", "CODE", "PROJECT_KIND",
                true, false, true, null, "WEB", "test_cases", 6, "ACTIVE", 1L);
        ProjectAttrDef updated = service.define(toMulti, OWNER);
        assertThat(updated).isNotNull();
        verify(audit).record(eq(OWNER), any(), eq("cat"), anyString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7608")
    @Test
    @DisplayName("A definition without a version is an add and never changes the one of that name; one with a version is a change and never adds")
    void anAddIsNotAChange() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        ProjectAttributeService service = TestBeans.assemble(ProjectAttributeService.class, List.of(attrs,
                mock(ProjectRepository.class), mock(ProjectPinner.class), mock(CommonCodeRepository.class),
                mock(WorkRuleEnforcementPolicy.class), audit, mock(TestStandings.class), CLOCK));
        when(attrs.findDefinition("test_cases")).thenReturn(Optional.of(flagDef("test_cases", "N")));
        when(attrs.findDefinition("gone")).thenReturn(Optional.empty());
        when(attrs.updateDefinition(any(), anyLong())).thenReturn(true);

        for (String nameKo : new String[] { "다른 이름", "test_cases" }) {
            DefinitionCommand add = new DefinitionCommand("test_cases", nameKo, null, null, null, null, null, null, null,
                    null, null, null, null, null);
            assertThatThrownBy(() -> service.define(add, OWNER)).as("an add named %s", nameKo)
                    .satisfies(failedWith(ConflictCode.DUPLICATE_KEY, "project_attribute", "test_cases"));
        }
        DefinitionCommand change = new DefinitionCommand("gone", "없음", null, null, null, null, null, null, null, null,
                null, null, null, 0L);
        assertThatThrownBy(() -> service.define(change, OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project attribute", "gone"));

        verify(attrs, never()).insertDefinition(any());
        verify(attrs, never()).updateDefinition(any(), anyLong());
        verify(audit, never()).record(any(), any(), anyString(), anyString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1348")
    @Test
    void projectAttributeServicePlanAndPlannedRulesEnforceCoverNullEmptyAndRequiredBranches() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        WorkRuleEnforcementPolicy rulesPolicy = mock(WorkRuleEnforcementPolicy.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        TestStandings standings = mock(TestStandings.class);
        ProjectAttributeService service = TestBeans.assemble(ProjectAttributeService.class, List.of(attrs, projects,
                mock(ProjectPinner.class), codes, rulesPolicy, audit, standings, CLOCK));

        when(rulesPolicy.defaultAfterProjectLock()).thenReturn(RulesEnforce.NONE);

        // plannedRulesEnforce: null plan, empty list, text value (code==null), code value.
        assertThat(service.plannedRulesEnforce(null)).isEmpty();
        assertThat(service.plannedRulesEnforce(new ValuesPlan("P1", Map.of(), List.of()))).isEmpty();
        assertThat(service.plannedRulesEnforce(
                new ValuesPlan("P1", Map.of(ProjectAttrDef.RULES_ENFORCE, List.of()), List.of())))
                .contains(RulesEnforce.NONE);
        assertThat(service.plannedRulesEnforce(new ValuesPlan("P1",
                Map.of(ProjectAttrDef.RULES_ENFORCE, List.of(ProjectAttrValue.ofText(ProjectAttrDef.RULES_ENFORCE, "NONE"))),
                List.of()))).contains(RulesEnforce.NONE);

        // plan() with adding=true, inputs=null: skips inactive, optional, and defaulted defs, throws REQUIRED for active required without default.
        ProjectAttrDef inactiveReq = ProjectAttrDef.of("old_req", "구필수", "Old", AttributeFormat.TEXT, null,
                false, false, true, false, 1, null, null, 1, CodeState.INACTIVE, 1L, AuthorId.OWNER, NOW);
        ProjectAttrDef defaultedReq = ProjectAttrDef.of("def_req", "기본필수", "Def", AttributeFormat.TEXT, null,
                false, false, true, false, 1, "abc", null, 2, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        ProjectAttrDef rulesDef = ProjectAttrDef.of(ProjectAttrDef.RULES_ENFORCE, "규칙", "Rules", AttributeFormat.CODE,
                CodeGroup.RULES_ENFORCEMENT, false, false, false, true, 1, "NONE", null, 3, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        ProjectAttrDef activeReq = ProjectAttrDef.of("req_attr", "필수", "Req", AttributeFormat.TEXT, null,
                false, false, true, false, 1, null, null, 4, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);

        when(attrs.definitions()).thenReturn(List.of(inactiveReq, defaultedReq, rulesDef, activeReq));
        assertThatThrownBy(() -> service.plan("P1", null, true))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));

        // Clearing RULES_ENFORCE on existing project passes code=null to RulesEnforce.parseStored.
        when(attrs.values("P1")).thenReturn(List.of(ProjectAttrValue.ofCode(ProjectAttrDef.RULES_ENFORCE,
                CodeGroup.RULES_ENFORCEMENT, CodeValue.of("ACK"), false)));
        ValuesPlan cleared = service.plan("P1", List.of(
                new ProjectAttrInput(ProjectAttrDef.RULES_ENFORCE, List.of(), null),
                ProjectAttrInput.single("req_attr", "ok")), false);
        assertThat(cleared.changes()).isTrue();
        assertThat(cleared.rows().get(ProjectAttrDef.RULES_ENFORCE)).isEmpty();

        // refreshStandingsIfAffected refreshes only when TEST_CI_GATE or TEST_CASES changed
        service.refreshStandingsIfAffected(null);
        service.refreshStandingsIfAffected(new ValuesPlan("P1", Map.of("req_attr", List.of()), List.of()));
        verify(standings, never()).refreshAllForProject(anyString());
        service.refreshStandingsIfAffected(new ValuesPlan("P1", Map.of(ProjectAttrDef.TEST_CI_GATE, List.of()), List.of()));
        verify(standings).refreshAllForProject("P1");
        service.refreshStandingsIfAffected(new ValuesPlan("P2", Map.of(ProjectAttrDef.TEST_CASES, List.of()), List.of()));
        verify(standings).refreshAllForProject("P2");
    }

    private static ProjectAttrDef rulesDefinition(String defaultValue) {
        return ProjectAttrDef.of(ProjectAttrDef.RULES_ENFORCE, "규칙", "Rules", AttributeFormat.CODE,
                CodeGroup.RULES_ENFORCEMENT, false, false, false, true, 1, defaultValue, null, 3, CodeState.ACTIVE, 1L,
                AuthorId.OWNER, NOW);
    }

    private static ProjectAttributeService attributeService(ProjectAttrRepository attrs, VerificationRepository verifications) {
        return TestBeans.assemble(ProjectAttributeService.class, List.of(attrs, mock(ProjectRepository.class),
                mock(ProjectPinner.class), mock(CommonCodeRepository.class), verifications, mock(OwnerAuditWriter.class),
                mock(TestStandings.class), CLOCK));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7856")
    @Test
    @DisplayName("the default of rules_enforce is in force for a project without a value of its own: at the gate, when its value is "
            + "cleared, and when its verification records are turned off")
    void theDefaultOfRulesEnforceIsInForceWithoutAValue() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        ProjectAttrDef definition = rulesDefinition("CHECK");
        when(attrs.definitions()).thenReturn(List.of(definition));
        when(attrs.findDefinition(ProjectAttrDef.RULES_ENFORCE)).thenReturn(Optional.of(definition));
        when(attrs.values("OWN")).thenReturn(List.of(ProjectAttrValue.ofCode(ProjectAttrDef.RULES_ENFORCE,
                CodeGroup.RULES_ENFORCEMENT, CodeValue.of("NONE"), false)));
        WorkRuleEnforcementPolicy policy = TestBeans.assemble(WorkRuleEnforcementPolicy.class, List.of(attrs,
                mock(VerificationRepository.class)));

        assertThat(policy.currentForGate("P1")).isEqualTo(RulesEnforce.CHECK);
        assertThat(policy.currentForGate("OWN")).isEqualTo(RulesEnforce.NONE);
        assertThat(attributeService(attrs, mock(VerificationRepository.class)).plannedRulesEnforce(
                new ValuesPlan("P1", Map.of(ProjectAttrDef.RULES_ENFORCE, List.of()), List.of()))).contains(RulesEnforce.CHECK);
        assertThatThrownBy(() -> policy.requireVerificationDisableAllowedAfterProjectLock(ProjectId.of("P1")))
                .satisfies(refusal("verification_required", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7857")
    @Test
    @DisplayName("a default of rules_enforce outside its values is refused, and CHECK is refused while a project without a value of "
            + "its own keeps no verification records")
    void aDefaultOfRulesEnforceThatCannotHoldIsRefused() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        when(attrs.findDefinition(ProjectAttrDef.RULES_ENFORCE)).thenReturn(Optional.of(rulesDefinition("NONE")));
        when(attrs.updateDefinition(any(), anyLong())).thenReturn(true);
        when(attrs.values("OWN")).thenReturn(List.of(ProjectAttrValue.ofCode(ProjectAttrDef.RULES_ENFORCE,
                CodeGroup.RULES_ENFORCEMENT, CodeValue.of("NONE"), false)));
        VerificationRepository verifications = mock(VerificationRepository.class);
        ProjectAttributeService service = attributeService(attrs, verifications);

        assertThatThrownBy(() -> service.define(defaultOfRules("STRICT"), OWNER))
                .satisfies(refusal("default_val", ValidationReason.UNKNOWN_VALUE, "STRICT"));
        when(verifications.projectsWithoutVerification()).thenReturn(Set.of("OWN", "P1"));
        assertThatThrownBy(() -> service.define(defaultOfRules("CHECK"), OWNER))
                .satisfies(refusal("default_val", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION));
        verify(attrs, never()).updateDefinition(any(), anyLong());

        when(verifications.projectsWithoutVerification()).thenReturn(Set.of("OWN"));
        service.define(defaultOfRules("CHECK"), OWNER);
        verify(attrs).updateDefinition(any(), eq(1L));
    }

    private static DefinitionCommand defaultOfRules(String value) {
        return new DefinitionCommand(ProjectAttrDef.RULES_ENFORCE, null, null, null, null, null, null, null, null, value, null,
                null, null, 1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1347")
    @Test
    void testStandingsCoversOfScopeGuardsSinceFilteringAndUnmetPreviewBothCiModesAndPagination() {
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        ProjectAttrRepository projectAttrs = mock(ProjectAttrRepository.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        TestStandings standings = TestBeans.assemble(TestStandings.class, List.of(cases, runs, projectAttrs, milestones));

        // 1. ofScope guards: null/empty caseIds, empty links, disabled link or retired/missing case.
        assertThat(standings.ofScope("P1", "M1", null, null)).isEmpty();
        assertThat(standings.ofScope("P1", "M1", List.of(), null)).isEmpty();

        when(cases.milestoneLinksAmong("P1", "M1", List.of("C1"))).thenReturn(Map.of());
        assertThat(standings.ofScope("P1", "M1", List.of("C1"), null)).isEmpty();

        when(cases.scopeCandidatesOfMilestone("P1", "M1")).thenReturn(List.of());
        assertThat(standings.of("P1", "M1")).isEmpty();

        TestCaseRepository.Case c1 = TestCases.active("P-TC-UNIT-0001", "P1");
        TestCaseRepository.Case c2 = TestCases.active("P-TC-UNIT-0002", "P1");
        when(cases.milestoneLinksAmong("P1", "M1", List.of(c1.id(), c2.id()))).thenReturn(Map.of(
                c1.id(), new TestCaseRepository.MilestoneLink("P1", c1.id(), "M1", true, 0L, "author", NOW),
                c2.id(), new TestCaseRepository.MilestoneLink("P1", c2.id(), "M1", false, 0L, "author", NOW)));
        when(cases.states("P1", Set.of(c1.id(), c2.id())))
                .thenReturn(Map.of(c1.id(), TestCaseState.ACTIVE, c2.id(), TestCaseState.RETIRED));
        assertThat(standings.ofScope("P1", "M1", List.of(c1.id(), c2.id()), null)).isEmpty();

        // refreshSummary updates eager test_ms_summary even when there are no enabled cases
        when(runs.ensureSummary("P1", "M1")).thenReturn(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 4L, 2L));
        assertThat(standings.refreshSummary("P1", "M1")).isEqualTo(TestTally.EMPTY);
        verify(runs).putSummary(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 4L, 2L));

        // refreshAllForProject refreshes every milestone of the project, in the order of the ids and not in that of the owner
        when(runs.ensureSummary("P1", "M2")).thenReturn(new TestRunRepository.Summary("P1", "M2", 0, 0, 0, 0, 1L, 1L));
        when(milestones.list(List.of("P1"), true)).thenReturn(List.of(
                new MilestoneRepository.Entry("P1", "M2", "2.0", null, MilestoneStatus.ACTIVE, 1L),
                new MilestoneRepository.Entry("P1", "M1", "1.0", null, MilestoneStatus.ACTIVE, 1L)));
        clearInvocations(runs);
        standings.refreshAllForProject("P1");
        InOrder byMilestoneId = inOrder(runs);
        byMilestoneId.verify(runs).putSummary(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 4L, 2L));
        byMilestoneId.verify(runs).putSummary(new TestRunRepository.Summary("P1", "M2", 0, 0, 0, 0, 1L, 1L));

        // the counts of a milestone come from its summary row, and what is not met is every member that is not met
        when(runs.summary("P1", "M_COV")).thenReturn(Optional.of(
                new TestRunRepository.Summary("P1", "M_COV", 5, 2, 1, 2, 4L, 2L)));
        TestStandings.MilestoneCounts counts = standings.milestoneCounts("P1", "M_COV");
        assertThat(counts).isEqualTo(new TestStandings.MilestoneCounts(5, 2, 1, 2));
        assertThat(counts.unmet()).isEqualTo(3);
        assertThat(standings.milestoneCounts("P1", "M_NONE")).isEqualTo(new TestStandings.MilestoneCounts(0, 0, 0, 0));

        // 2. of(project, milestone, since) filters out states at or before since.
        List<ProjectAttrDef> defs = List.of(flagDef(ProjectAttrDef.TEST_CASES, "Y"),
                flagDef(ProjectAttrDef.TEST_CI_GATE, "N"));
        when(projectAttrs.definitions()).thenReturn(defs);
        when(projectAttrs.values("P1")).thenReturn(List.of());
        when(cases.scopeCandidatesOfMilestone("P1", "M1")).thenReturn(TestCases.candidates(c1, c2));
        Map<String, TestRunRepository.CaseState> mutableStates = new LinkedHashMap<>();
        mutableStates.put(c1.id(), new TestRunRepository.CaseState(c1.id(), TestOutcome.PASS, false, "R1", 2, NOW));
        mutableStates.put(c2.id(), new TestRunRepository.CaseState(c2.id(), TestOutcome.PASS, false, "R2", 3,
                NOW.plusSeconds(10)));
        when(runs.countedStates("P1", "M1", false)).thenReturn(mutableStates);
        Map<String, TestStanding> afterSince = standings.of("P1", "M1", NOW);
        assertThat(afterSince).containsEntry(c1.id(), TestStanding.NOT_RUN).containsEntry(c2.id(), TestStanding.MET);
        // the count takes the groups of the database and reads the window only for the passes on retry
        when(runs.stateCounts("P1", "M1", false)).thenReturn(List.of(
                new TestRunRepository.StateCount(TestOutcome.PASS, false, null, 4),
                new TestRunRepository.StateCount(null, false, null, 2),
                new TestRunRepository.StateCount(TestOutcome.PASS, true, "C1", 1),
                new TestRunRepository.StateCount(TestOutcome.PASS, true, "C2", 1)));
        when(runs.flakyInWindow("P1", "M1", List.of("C1", "C2"), TestStanding.UNSTABLE_WINDOW, false))
                .thenReturn(Map.of("C1", TestStanding.UNSTABLE_LIMIT, "C2", 1));
        assertThat(standings.tally("P1", "M1")).isEqualTo(new TestTally(8, 5, 2, 0, 0, 0, 1));

        // 3. The cases of a page with their standing; a page that holds every shown case has no next one.
        when(cases.milestoneCasePage("P1", "M1", MilestoneCaseView.UNMET, null, "", 3, false)).thenReturn(List.of(
                new TestCaseRepository.CaseCandidate("C1", "UNIT", "T1", null, false),
                new TestCaseRepository.CaseCandidate("C2", "MANUAL", "T2", TestOutcome.FAIL, false)));
        when(runs.countedStatesAmong("P1", "M1", List.of("C1", "C2"), false)).thenReturn(
                Map.of("C2", new TestRunRepository.CaseState("C2", TestOutcome.FAIL, false, "R2", 3, NOW)));
        assertThat(standings.milestoneCases("P1", "M1", MilestoneCaseView.UNMET, null, "", 2)).isEqualTo(
                new TestStandings.MilestoneCasePage(List.of(
                        new TestStandings.MilestoneCase("C1", "UNIT", "T1", TestStanding.NOT_RUN, null),
                        new TestStandings.MilestoneCase("C2", "MANUAL", "T2", TestStanding.FAIL, "R2")), null));

        // 4. Candidates that passed on a retry and stand as met are left out, and the rest of the page is read after them.
        when(projectAttrs.values("P1")).thenReturn(List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")));
        when(cases.milestoneCasePage("P1", "M1", MilestoneCaseView.UNMET, null, "", 3, true)).thenReturn(List.of(
                new TestCaseRepository.CaseCandidate("C1", "UNIT", "T1", TestOutcome.PASS, true),
                new TestCaseRepository.CaseCandidate("C2", "UNIT", "T2", TestOutcome.PASS, true),
                new TestCaseRepository.CaseCandidate("C3", "UNIT", "T3", TestOutcome.PASS, true)));
        when(runs.flakyInWindow(eq("P1"), eq("M1"), any(), eq(TestStanding.UNSTABLE_WINDOW), eq(true)))
                .thenReturn(Map.of("C1", 1, "C2", 1, "C3", TestStanding.UNSTABLE_LIMIT));
        when(cases.milestoneCasePage("P1", "M1", MilestoneCaseView.UNMET, null, "C3", 6, true)).thenReturn(List.of(
                new TestCaseRepository.CaseCandidate("C4", "UNIT", "T4", TestOutcome.FAIL, false),
                new TestCaseRepository.CaseCandidate("C5", "UNIT", "T5", null, false)));
        TestStandings.MilestoneCasePage page = standings.milestoneCases("P1", "M1", MilestoneCaseView.UNMET, null, "", 2);
        assertThat(page.cases()).extracting(TestStandings.MilestoneCase::caseId, TestStandings.MilestoneCase::standing)
                .containsExactly(tuple("C3", TestStanding.UNSTABLE), tuple("C4", TestStanding.FAIL));
        assertThat(page.next()).isEqualTo("C4");

        // 5. However many candidates stand as met, each further page is twice as large, up to 1000 rows.
        List<Integer> batches = new ArrayList<>();
        when(cases.milestoneCasePage(eq("P1"), eq("M2"), eq(MilestoneCaseView.UNMET), eq(null), anyString(), anyInt(), eq(true)))
                .thenAnswer(call -> {
                    int batch = call.getArgument(5);
                    batches.add(batch);
                    return batches.size() < 11 ? Collections.nCopies(batch,
                            new TestCaseRepository.CaseCandidate("C", "UNIT", "T", TestOutcome.PASS, false)) : List.of();
                });
        assertThat(standings.milestoneCases("P1", "M2", MilestoneCaseView.UNMET, null, "", 2).cases()).isEmpty();
        assertThat(batches).containsExactly(3, 6, 12, 24, 48, 96, 192, 384, 768, 1000, 1000);
    }
}
