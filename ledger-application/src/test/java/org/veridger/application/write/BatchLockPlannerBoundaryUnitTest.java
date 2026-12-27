// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;

@VeridgerKind("UNIT")
class BatchLockPlannerBoundaryUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5830")
    @Test
    @DisplayName("BatchLockPlanner pins milestones in canonical order across Deliverable, Link, TestCaseSave, TestScope, and null-target Verification")
    void pinsMilestonesAcrossAllTestAndDeliverableBatchOps() {
        Rows rows = mock(Rows.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CorrectOperation correctOp = mock(CorrectOperation.class);
        WriteGate gate = mock(WriteGate.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        TestCaseRepository testCases = mock(TestCaseRepository.class);
        TestScopeRepository testScopes = mock(TestScopeRepository.class);
        MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);

        grantEverything(gate);
        when(codes.catalog(CodeGroup.RELATION_KIND))
                .thenReturn(new CodeCatalog(CodeGroup.RELATION_KIND, List.of()));
        when(projects.existsById(ProjectId.of("p1"))).thenReturn(true);
        Project demoProj = mock(Project.class);
        when(demoProj.id()).thenReturn(ProjectId.of("p1"));
        when(projects.findByCode(ProjectCode.of("DEMO"))).thenReturn(Optional.of(demoProj));

        when(testCases.findCase("DEMO-TC-UNIT-0001"))
                .thenReturn(Optional.of(TestCases.active("DEMO-TC-UNIT-0001", "p1")));
        when(testCases.caseMilestones("p1", "DEMO-TC-UNIT-0001"))
                .thenReturn(List.of(new TestCaseRepository.CaseMilestone("ms-2", false, 1L, "u", T0)));

        MilestoneRepository.Stored m3 = new MilestoneRepository.Stored("ms-3", "3.0", null, MilestoneStatus.ACTIVE, 3, 0L);
        MilestoneRepository.Stored m5 = new MilestoneRepository.Stored("ms-5", "5.0", null, MilestoneStatus.ACTIVE, 5, 0L);
        MilestoneRepository.Stored m6 = new MilestoneRepository.Stored("ms-6", "6.0", null, MilestoneStatus.ACTIVE, 6, 0L);
        when(milestoneRows.find("p1", "3.0")).thenReturn(Optional.of(m3));
        when(milestoneRows.find("p1", "5.0")).thenReturn(Optional.of(m5));
        when(milestoneRows.find("p1", "6.0")).thenReturn(Optional.of(m6));
        when(milestoneRows.milestonesForItem("p1", HistoryEntity.TASK, "DEMO-T-0001"))
                .thenReturn(List.of(m6));

        when(testScopes.selectors(new TestScopeRepository.Owner("ISSUE", "DEMO-I-0001")))
                .thenReturn(List.of(new TestScopeRepository.Selector("p1", "ISSUE", "DEMO-I-0001", 1, "ms-1",
                        TestSelectorMode.INCLUDE, TestPatternKind.CASE, "DEMO-TC-UNIT-0001", "u", T0)));
        when(testScopes.selectors(new TestScopeRepository.Owner("TASK", "DEMO-T-0001")))
                .thenReturn(List.of());

        BatchLockPlanner planner = new BatchLockPlanner(rows, projects, correctOp, gate, codes, lookup,
                testCases,
                new BatchMilestonePins(testCases, testScopes, milestoneRows, milestonePin));

        List<BatchOpInput> ops = List.of(
                new BatchOpInput.RecordDeliverable("issue", "DEMO-I-0001", "code_change", "ref1", "r",
                        null, "sum", null, null, null, Boolean.TRUE, null),
                new BatchOpInput.RecordDeliverable("issue", "   ", "code_change", "ref2", "r",
                        null, "sum", null, null, null, Boolean.TRUE, null),
                new BatchOpInput.RecordDeliverable("issue", "UNKNOWN-I-0001", "code_change", "ref3", "r",
                        null, "sum", null, null, null, Boolean.TRUE, null),
                new BatchOpInput.Link("test_case_milestone", "DEMO-TC-UNIT-0001", "ms-4", "r", Boolean.FALSE),
                new BatchOpInput.Link("test_case_milestone", "   ", "ms-4", "r", Boolean.FALSE),
                new BatchOpInput.Link("test_case_milestone", "DEMO-TC-UNIT-0001", "   ", "r", Boolean.FALSE),
                new BatchOpInput.Link("test_case_milestone", null, null, "r", Boolean.FALSE),
                new BatchOpInput.Link("test_case_milestone", "DEMO-TC-UNIT-0001", Character.toString(0x3164), "r", Boolean.FALSE),
                new BatchOpInput.Link("test_case_milestone", "DEMO-TC-UNIT-0001", "\u0007ms-9", "r", Boolean.FALSE),
                new BatchOpInput.TestCaseSave("p1", "DEMO-TC-UNIT-0001", 0L, null, "T", null, "P", null, null, null,
                        null, null, null, null, null, null, null, null, null, "r"),
                new BatchOpInput.TestCaseSave("p1", "   ", null, "UNIT", "T2", null, "P2", null, null, null,
                        null, null, null, null, null, null, java.util.Arrays.asList("ms-7", "   ", null),
                        java.util.Arrays.asList("3.0", "   ", null), null, "r"),
                new BatchOpInput.TestScope("p1", "task", "DEMO-T-0001", "add", "   ", "5.0", "include", "tag", "a",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "task", "DEMO-T-0001", "add", null, "   ", "include", "tag", "b",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "spec", "DEMO-S-0001", "add", null, null, "include", "tag", "c",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "issue", "   ", "add", null, null, "include", "tag", "d",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "   ", "DEMO-I-0001", "add", null, null, "include", "tag", "e",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "task", "none", "add", "ms-8", null, "include", "tag", "a",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "task", "none", "add", "   ", "6.0", "include", "tag", "a",
                        null, "r"),
                new BatchOpInput.TestScope("p1", "task", "none", "add", "   ", "   ", "include", "tag", "a",
                        null, "r"),
                new BatchOpInput.RecordVerification("p1", null, "summary", List.of(), "PASS", "r", null, null, null));

        planner.acquireLocks(AuthorId.of("claude:a"), ops);

        InOrder order = inOrder(milestonePin);
        order.verify(milestonePin).pin("p1", "ms-1");
        order.verify(milestonePin).pin("p1", "ms-2");
        order.verify(milestonePin).pin("p1", "ms-3");
        order.verify(milestonePin).pin("p1", "ms-4");
        order.verify(milestonePin).pin("p1", "ms-5");
        order.verify(milestonePin).pin("p1", "ms-6");
        order.verify(milestonePin).pin("p1", "ms-7");
        order.verify(milestonePin).pin("p1", "ms-8");
        // nothing is looked up for a text that shows nothing or may not be an id: the operation refuses it
        verifyNoMoreInteractions(milestonePin);
        verify(rows).pinProject(ProjectId.of("p1"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5831")
    @Test
    @DisplayName("BatchLockPlanner throws CONCURRENT_MODIFICATION when relation kind direction lock fails")
    void throwsConcurrentModificationWhenHoldDirectionFails() {
        Rows rows = mock(Rows.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CorrectOperation correctOp = mock(CorrectOperation.class);
        WriteGate gate = mock(WriteGate.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        TestCaseRepository testCases = mock(TestCaseRepository.class);
        TestScopeRepository testScopes = mock(TestScopeRepository.class);
        MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);

        CommonCode blocks = new CommonCode(CodeGroup.RELATION_KIND, CodeValue.of("BLOCKS"), "차단", "Blocks",
                null, null, 1, CodeState.ACTIVE, CodeDirection.GIVEN, AuthorId.OWNER);
        when(codes.catalog(CodeGroup.RELATION_KIND))
                .thenReturn(new CodeCatalog(CodeGroup.RELATION_KIND, List.of(blocks)));
        when(codes.holdDirection(CodeGroup.RELATION_KIND, CodeValue.of("BLOCKS"), CodeDirection.GIVEN))
                .thenReturn(false);

        BatchLockPlanner planner = new BatchLockPlanner(rows, projects, correctOp, gate, codes, lookup,
                testCases,
                new BatchMilestonePins(testCases, testScopes, milestoneRows, milestonePin));

        List<BatchOpInput> ops = List.of(
                new BatchOpInput.Link("BLOCKS", "DEMO-I-0001", "DEMO-I-0002", "r", Boolean.FALSE));

        assertThatThrownBy(() -> planner.acquireLocks(AuthorId.of("claude:a"), ops))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7724")
    @Test
    @DisplayName("BatchLockPlanner pins the milestone whose items an earlier op of the batch links or unlinks, by id or by name, and not a milestone that an op creates or changes without items")
    void pinsTheMilestoneThatAMilestoneOpOfTheBatchChanges() {
        Rows rows = mock(Rows.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        when(codes.catalog(CodeGroup.RELATION_KIND)).thenReturn(new CodeCatalog(CodeGroup.RELATION_KIND, List.of()));
        when(projects.existsById(ProjectId.of("p1"))).thenReturn(true);
        when(milestoneRows.find("p1", "2.0")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("ms-b", "2.0", null, MilestoneStatus.ACTIVE, 2, 0L)));
        when(milestoneRows.find("p1", "4.0")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("ms-d", "4.0", null, MilestoneStatus.ACTIVE, 4, 0L)));
        when(milestoneRows.find("p1", "가")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("ms-e", "가", null, MilestoneStatus.ACTIVE, 5, 0L)));
        WriteGate gate = mock(WriteGate.class);
        grantEverything(gate);
        BatchLockPlanner planner = new BatchLockPlanner(rows, projects, mock(CorrectOperation.class), gate,
                codes, mock(EntityLookupRepository.class), mock(TestCaseRepository.class),
                new BatchMilestonePins(mock(TestCaseRepository.class), mock(TestScopeRepository.class), milestoneRows,
                        milestonePin));
        BatchOpInput.MilestoneItems oneTask = new BatchOpInput.MilestoneItems(null, null, List.of("DEMO-T-0001"));
        BatchOpInput.MilestoneItems none = new BatchOpInput.MilestoneItems(List.of(), null, null);

        planner.acquireLocks(AuthorId.of("claude:a"), List.of(
                new BatchOpInput.Milestone("p1", null, "r", null, "ms-c", null, null, oneTask, null, null, null, null),
                new BatchOpInput.Milestone("p1", "2.0", "r", null, null, oneTask, null),
                // the same name in its decomposed form
                new BatchOpInput.Milestone("p1", Normalizer.normalize("가", Normalizer.Form.NFD), "r", null, null, oneTask, null),
                new BatchOpInput.Milestone("p1", "3.0", "r", Boolean.TRUE, null, oneTask, null),
                new BatchOpInput.Milestone("p1", "4.0", "r", null, "renamed", none, null)));

        InOrder order = inOrder(milestonePin);
        order.verify(milestonePin).pin("p1", "ms-b");
        order.verify(milestonePin).pin("p1", "ms-c");
        order.verify(milestonePin).pin("p1", "ms-e");
        order.verifyNoMoreInteractions();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7725")
    @Test
    @DisplayName("a batch pins the project and then the specifications that a new case names or that a case is linked to, and asks for the grants of both")
    void pinsTheSpecificationsOfCases() {
        Rows rows = mock(Rows.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        TestCaseRepository testCases = mock(TestCaseRepository.class);
        WriteGate gate = mock(WriteGate.class);
        ProjectId project = ProjectId.of("p1");
        SpecId first = SpecId.of("DEMO-S-0001");
        SpecId second = SpecId.of("DEMO-S-0002");
        grantEverything(gate);
        when(codes.catalog(CodeGroup.RELATION_KIND)).thenReturn(new CodeCatalog(CodeGroup.RELATION_KIND, List.of()));
        when(projects.existsById(project)).thenReturn(true);
        when(testCases.findCase("DEMO-TC-UNIT-0001"))
                .thenReturn(Optional.of(TestCases.active("DEMO-TC-UNIT-0001", "p1")));
        for (SpecId id : List.of(first, second)) {
            Spec spec = mock(Spec.class);
            when(spec.id()).thenReturn(id);
            when(spec.projectId()).thenReturn(project);
            when(rows.findSpec(id)).thenReturn(Optional.of(spec));
            when(rows.spec(id)).thenReturn(spec);
            when(rows.pinSpec(id)).thenReturn(project);
        }
        BatchLockPlanner planner = new BatchLockPlanner(rows, projects, mock(CorrectOperation.class), gate, codes,
                mock(EntityLookupRepository.class), testCases,
                new BatchMilestonePins(testCases, mock(TestScopeRepository.class), mock(MilestoneRepository.class),
                        mock(TestMilestonePin.class)));

        planner.acquireLocks(AuthorId.of("claude:a"), List.of(
                new BatchOpInput.TestCaseSave("p1", null, null, "UNIT", "T", null, "P", null, null, null, null, null, null, null,
                        null, null, null, null, List.of("DEMO-S-0002"), "r"),
                new BatchOpInput.Link("test_case_spec", "DEMO-TC-UNIT-0001", "DEMO-S-0001", "r", Boolean.FALSE)));

        InOrder order = inOrder(rows);
        order.verify(rows).pinProject(project);
        order.verify(rows).pinSpec(first);
        order.verify(rows).pinSpec(second);
        ArgumentCaptor<Collection<Target>> asked = ArgumentCaptor.captor();
        verify(gate).authorizeAvailable(any(), asked.capture());
        assertThat(asked.getValue()).contains(new Target(project, Scope.TEST_SYNC), new Target(project, Scope.SPEC_UPDATE));
    }

    private static void grantEverything(WriteGate gate) {
        when(gate.authorizeAvailable(any(), any()))
                .thenAnswer(call -> Set.copyOf(call.<Collection<Target>>getArgument(1)));
    }
}
