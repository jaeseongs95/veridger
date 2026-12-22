// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.admin.ProjectAttributeService.ValuesPlan;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.TestStandings.UnmetCase;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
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
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.workrule.RulesEnforce;

class ProjectAttributesBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final OwnerIdentity OWNER = OwnerIdentity.of("admin");

    private static ProjectAttrDef flagDef(String name, String defaultVal) {
        return ProjectAttrDef.of(name, name, name, AttributeFormat.FLAG, null, false, false, false, true, 1,
                defaultVal, null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
    }

    @Test
    void projectAttributeServiceDefineCoversDuplicateNoOpSystemInUseShowWhenAndVersionConflict() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        WorkRuleEnforcementPolicy rulesPolicy = mock(WorkRuleEnforcementPolicy.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        TestStandings standings = mock(TestStandings.class);
        ProjectAttributeService service = new ProjectAttributeService(attrs, projects, codes, rulesPolicy, audit,
                standings, CLOCK);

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

    @Test
    @DisplayName("A definition without a version is an add and never changes the one of that name; one with a version is a change and never adds")
    void anAddIsNotAChange() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        ProjectAttributeService service = new ProjectAttributeService(attrs, mock(ProjectRepository.class),
                mock(CommonCodeRepository.class), mock(WorkRuleEnforcementPolicy.class), audit,
                mock(TestStandings.class), CLOCK);
        when(attrs.findDefinition("test_cases")).thenReturn(Optional.of(flagDef("test_cases", "N")));
        when(attrs.findDefinition("gone")).thenReturn(Optional.empty());
        when(attrs.updateDefinition(any(), anyLong())).thenReturn(true);

        for (String nameKo : new String[] { "다른 이름", "test_cases" }) {
            DefinitionCommand add = new DefinitionCommand("test_cases", nameKo, null, null, null, null, null, null, null,
                    null, null, null, null, null);
            assertThatThrownBy(() -> service.define(add, OWNER)).as("an add named %s", nameKo)
                    .satisfies(failedWith(ConflictCode.DUPLICATE_KEY, "project attribute test_cases"));
        }
        DefinitionCommand change = new DefinitionCommand("gone", "없음", null, null, null, null, null, null, null, null,
                null, null, null, 0L);
        assertThatThrownBy(() -> service.define(change, OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project attribute", "gone"));

        verify(attrs, never()).insertDefinition(any());
        verify(attrs, never()).updateDefinition(any(), anyLong());
        verify(audit, never()).record(any(), any(), anyString(), anyString());
    }

    @Test
    void projectAttributeServicePlanAndPlannedRulesEnforceCoverNullEmptyAndRequiredBranches() {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        WorkRuleEnforcementPolicy rulesPolicy = mock(WorkRuleEnforcementPolicy.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        TestStandings standings = mock(TestStandings.class);
        ProjectAttributeService service = new ProjectAttributeService(attrs, projects, codes, rulesPolicy, audit,
                standings, CLOCK);

        when(rulesPolicy.parseCandidate(null)).thenReturn(RulesEnforce.NONE);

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

        // Clearing RULES_ENFORCE on existing project passes code=null to rulesPolicy.parseCandidate.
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

    private static TestCaseRepository.Case activeCase(String id, long no, String title, @Nullable String testRef) {
        return new TestCaseRepository.Case(id, "P1", "UNIT", no, no, title, "Purpose " + no, null, null, null,
                TestCasePriority.P2, testRef, testRef == null ? null : "h" + no,
                testRef == null ? "title:" + no : testRef, "junit5", null, null, null, TestCaseState.ACTIVE, 1L,
                "author", NOW, "author", NOW);
    }

    @Test
    void testStandingsCoversOfScopeGuardsSinceFilteringAndUnmetPreviewBothCiModesAndPagination() {
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        ProjectAttrRepository projectAttrs = mock(ProjectAttrRepository.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        TestStandings standings = new TestStandings(cases, runs, waivers, projectAttrs, milestones);

        // 1. ofScope guards: null/empty caseIds, empty links, disabled link or retired/missing case.
        assertThat(standings.ofScope("P1", "M1", null, null)).isEmpty();
        assertThat(standings.ofScope("P1", "M1", List.of(), null)).isEmpty();

        when(cases.milestoneLinksAmong("P1", "M1", List.of("C1"))).thenReturn(Map.of());
        assertThat(standings.ofScope("P1", "M1", List.of("C1"), null)).isEmpty();

        when(cases.enabledCasesOfMilestone("P1", "M1")).thenReturn(List.of());
        assertThat(standings.of("P1", "M1")).isEmpty();

        TestCaseRepository.Case retiredC2 = new TestCaseRepository.Case("C2", "P1", "UNIT", 2L, 2L, "T2", "P2",
                null, null, null, TestCasePriority.P2, "pkg.A.t2()", "h2", "pkg.A.t2()", "junit5", null, null, null,
                TestCaseState.RETIRED, 1L, "author", NOW, "author", NOW);
        when(cases.milestoneLinksAmong("P1", "M1", List.of("C1", "C2"))).thenReturn(Map.of(
                "C1", new TestCaseRepository.MilestoneLink("P1", "C1", "M1", true, 0L, "author", NOW),
                "C2", new TestCaseRepository.MilestoneLink("P1", "C2", "M1", false, 0L, "author", NOW)));
        when(cases.cases(Set.of("C1", "C2"))).thenReturn(Map.of("C1", activeCase("C1", 1, "T1", "pkg.A.t1()"),
                "C2", retiredC2));
        assertThat(standings.ofScope("P1", "M1", List.of("C1", "C2"), null)).isEmpty();

        // refreshSummary updates eager test_ms_summary even when there are no enabled cases
        when(runs.ensureSummary("P1", "M1")).thenReturn(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 0, 4L, 2L));
        assertThat(standings.refreshSummary("P1", "M1")).isEqualTo(TestTally.EMPTY);
        verify(runs).putSummary(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 0, 4L, 2L));

        // refreshAllForProject refreshes every milestone listed for project and persists summary
        when(milestones.list(List.of("P1"), true)).thenReturn(List.of(
                new MilestoneRepository.Entry("P1", "M1", "1.0", null, MilestoneStatus.ACTIVE, 1L)));
        standings.refreshAllForProject("P1");
        verify(runs, org.mockito.Mockito.times(2))
                .putSummary(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 0, 4L, 2L));

        // milestoneCoverage subtracts both met and waived from members to compute exact unmet count
        when(runs.summary("P1", "M_COV")).thenReturn(Optional.of(
                new TestRunRepository.Summary("P1", "M_COV", 5, 2, 1, 1, 1, 4L, 2L)));
        when(cases.unmetCandidatesPage("P1", "M_COV", "", 25, false)).thenReturn(List.of());
        TestStandings.MilestoneCoverage coverage = standings.milestoneCoverage("P1", "M_COV", 10);
        assertThat(coverage.hasCases()).isTrue();
        assertThat(coverage.members()).isEqualTo(5);
        assertThat(coverage.met()).isEqualTo(2);
        assertThat(coverage.failed()).isEqualTo(1);
        assertThat(coverage.notRun()).isEqualTo(1);
        assertThat(coverage.waived()).isEqualTo(1);
        assertThat(coverage.unmet()).isEqualTo(2);

        // 2. of(project, milestone, since) filters out states at or before since.
        List<ProjectAttrDef> defs = List.of(flagDef(ProjectAttrDef.TEST_CASES, "Y"),
                flagDef(ProjectAttrDef.TEST_CI_GATE, "N"));
        when(projectAttrs.definitions()).thenReturn(defs);
        when(projectAttrs.values("P1")).thenReturn(List.of());
        TestCaseRepository.Case c1 = activeCase("C1", 1, "T1", "pkg.A.t1()");
        TestCaseRepository.Case c2 = activeCase("C2", 2, "T2", "pkg.A.t2()");
        when(cases.enabledCasesOfMilestone("P1", "M1")).thenReturn(List.of(c1, c2));
        Map<String, TestRunRepository.CaseState> mutableStates = new LinkedHashMap<>();
        mutableStates.put("C1", new TestRunRepository.CaseState("C1", TestOutcome.PASS, false, "R1", 2, NOW));
        mutableStates.put("C2", new TestRunRepository.CaseState("C2", TestOutcome.PASS, false, "R2", 3,
                NOW.plusSeconds(10)));
        when(runs.countedStates("P1", "M1", false)).thenReturn(mutableStates);
        when(waivers.ofMilestone("P1", "M1", List.of(TestWaiverState.APPROVED))).thenReturn(List.of());
        Map<String, TestStanding> afterSince = standings.of("P1", "M1", NOW);
        assertThat(afterSince).containsEntry("C1", TestStanding.NOT_RUN).containsEntry("C2", TestStanding.MET);

        // 2b. APPROVED waiver on milestone waives a failing case in TestStandings.of
        Map<String, TestRunRepository.CaseState> failingStates = new LinkedHashMap<>();
        failingStates.put("C1", new TestRunRepository.CaseState("C1", TestOutcome.FAIL, false, "R1", 2, NOW));
        when(runs.countedStates("P1", "M1", false)).thenReturn(failingStates);
        when(waivers.ofMilestone("P1", "M1", List.of(TestWaiverState.APPROVED))).thenReturn(List.of(
                new TestWaiverRepository.Waiver("w-ok", "P1", "M1", "C1",
                        org.veridger.domain.rule.TestWaiverKind.FAIL, "waived", TestWaiverState.APPROVED,
                        "claude:a", NOW, "claude:r", NOW, "approved", 1L)));
        Map<String, TestStanding> withWaiver = standings.of("P1", "M1");
        assertThat(withWaiver.get("C1")).isEqualTo(TestStanding.WAIVED);
        when(waivers.ofMilestone("P1", "M1", List.of(TestWaiverState.APPROVED))).thenReturn(List.of());

        // 3. unmetPreview guards: limit <= 0, includeCi=false keyset empty and non-empty.
        assertThat(standings.unmetPreview("P1", "M1", 0)).isEmpty();

        // includeCi=false, empty candidates -> empty list.
        when(cases.unmetCandidatesPage("P1", "M1", "", 25, false)).thenReturn(List.of());
        assertThat(standings.unmetPreview("P1", "M1", 5)).isEmpty();

        // includeCi=false, keyset unmet candidates return NOT_RUN / FAIL without loading full catalog.
        when(cases.unmetCandidatesPage("P1", "M1", "", 25, false)).thenReturn(List.of(
                new TestCaseRepository.UnmetCandidate("C1", "UNIT", "T1", "pkg.A.t1()", null, false),
                new TestCaseRepository.UnmetCandidate("C2", "MANUAL", "C2", null, TestOutcome.FAIL, false)));
        List<UnmetCase> noCiUnmet = standings.unmetPreview("P1", "M1", 5);
        assertThat(noCiUnmet).hasSize(2);
        assertThat(noCiUnmet.getFirst().kindCode()).isEqualTo("UNIT");
        assertThat(noCiUnmet.getFirst().title()).isEqualTo("T1");
        assertThat(noCiUnmet.getFirst().testRef()).isEqualTo("pkg.A.t1()");
        assertThat(noCiUnmet.getFirst().standing()).isEqualTo(TestStanding.NOT_RUN);
        assertThat(noCiUnmet.get(1).title()).isEqualTo("C2");
        assertThat(noCiUnmet.get(1).kindCode()).isEqualTo("MANUAL");
        assertThat(noCiUnmet.get(1).testRef()).isNull();
        assertThat(noCiUnmet.get(1).standing()).isEqualTo(TestStanding.FAIL);

        // 4. includeCi=true keyset pagination, flaky window filtering (satisfied vs unstable), multi-batch, and early limit stop.
        when(projectAttrs.values("P1")).thenReturn(List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")));

        // 4a. Empty first batch stops immediately.
        when(cases.unmetCandidatesPage("P1", "M1", "", 25, true)).thenReturn(List.of());
        assertThat(standings.unmetPreview("P1", "M1", 2)).isEmpty();

        // 4b. Full batch (25 items) of flaky PASS cases where 24 are stable (flaky count 1 -> MET) and 1 is UNSTABLE,
        // followed by a second, larger batch with FAIL + NOT_RUN hitting limit=2!
        List<TestCaseRepository.UnmetCandidate> page1 = new ArrayList<>();
        Map<String, Integer> page1Window = new LinkedHashMap<>();
        for (int i = 1; i <= 25; i++) {
            String cid = String.format("P-TC-UNIT-%04d", i);
            page1.add(new TestCaseRepository.UnmetCandidate(cid, "UNIT", "Title " + i, "k" + i, TestOutcome.PASS, true));
            page1Window.put(cid, i == 25 ? TestStanding.UNSTABLE_LIMIT : 1);
        }
        List<TestCaseRepository.UnmetCandidate> page2 = List.of(
                new TestCaseRepository.UnmetCandidate("P-TC-UNIT-0026", "UNIT", "Title 26", "k26", TestOutcome.FAIL, false),
                new TestCaseRepository.UnmetCandidate("P-TC-UNIT-0027", "UNIT", "Title 27", "k27", null, false));
        when(cases.unmetCandidatesPage("P1", "M1", "", 25, true)).thenReturn(page1);
        when(runs.flakyInWindow(eq("P1"), eq("M1"), any(), eq(TestStanding.UNSTABLE_WINDOW), eq(true)))
                .thenReturn(page1Window);
        when(cases.unmetCandidatesPage("P1", "M1", "P-TC-UNIT-0025", 50, true)).thenReturn(page2);

        List<UnmetCase> ciPreview = standings.unmetPreview("P1", "M1", 2);
        assertThat(ciPreview).hasSize(2);
        assertThat(ciPreview.get(0).caseId()).isEqualTo("P-TC-UNIT-0025");
        assertThat(ciPreview.get(0).standing()).isEqualTo(TestStanding.UNSTABLE);
        assertThat(ciPreview.get(1).caseId()).isEqualTo("P-TC-UNIT-0026");
        assertThat(ciPreview.get(1).standing()).isEqualTo(TestStanding.FAIL);

        // 4c. Short batch (< 25) terminates cleanly after emitting fewer than limit.
        when(cases.unmetCandidatesPage("P1", "M1", "", 25, true)).thenReturn(List.of(
                new TestCaseRepository.UnmetCandidate("P-TC-UNIT-0030", "UNIT", "Title 30", "k30", null, false)));
        List<UnmetCase> shortBatch = standings.unmetPreview("P1", "M1", 5);
        assertThat(shortBatch).singleElement().satisfies(u -> {
            assertThat(u.caseId()).isEqualTo("P-TC-UNIT-0030");
            assertThat(u.standing()).isEqualTo(TestStanding.NOT_RUN);
        });
    }
}
