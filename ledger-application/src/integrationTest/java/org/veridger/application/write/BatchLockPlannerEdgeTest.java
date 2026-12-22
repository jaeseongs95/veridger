// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.MilestoneResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Edge, boundary, and concurrent-move tests for {@link BatchLockPlanner} across all batch operation kinds.
 */
@LedgerServiceTest
class BatchLockPlannerEdgeTest {

    private static class DelegatingRows extends Rows {

        private final Rows delegate;

        DelegatingRows(Rows delegate) {
            super(null, null, null, null, null, null);
            this.delegate = delegate;
        }

        @Override
        public Optional<Issue> findIssue(IssueId id) {
            return delegate.findIssue(id);
        }

        @Override
        public Optional<Spec> findSpec(SpecId id) {
            return delegate.findSpec(id);
        }

        @Override
        public Optional<Task> findTask(TaskId id) {
            return delegate.findTask(id);
        }

        @Override
        public Optional<Criterion> findCriterion(CriterionId id) {
            return delegate.findCriterion(id);
        }

        @Override
        public Spec spec(SpecId id) {
            return delegate.spec(id);
        }

        @Override
        public void pinProject(ProjectId id) {
            delegate.pinProject(id);
        }

        @Override
        public boolean pinIssue(IssueId id) {
            return delegate.pinIssue(id);
        }

        @Override
        public ProjectId pinSpec(SpecId id) {
            return delegate.pinSpec(id);
        }

        @Override
        public boolean pinSpecInProject(SpecId id, ProjectId project) {
            return delegate.pinSpecInProject(id, project);
        }

        @Override
        public ProjectId pinTask(TaskId id) {
            return delegate.pinTask(id);
        }

        @Override
        public ProjectId pinCriterion(CriterionId id) {
            return delegate.pinCriterion(id);
        }
    }

    private BatchLockPlanner plannerWith(Scenario s, Rows customRows) {
        return planner(s, customRows, s.bean(TestMilestonePin.class));
    }

    private static BatchLockPlanner plannerPinning(Scenario s, TestMilestonePin pin) {
        return planner(s, s.bean(Rows.class), pin);
    }

    private static BatchLockPlanner planner(Scenario s, Rows rows, TestMilestonePin pin) {
        return new BatchLockPlanner(rows, s.bean(ProjectRepository.class), s.bean(CorrectOperation.class),
                s.bean(WriteGate.class), s.bean(CommonCodeRepository.class), s.bean(EntityLookupRepository.class),
                s.bean(TestCaseRepository.class), s.bean(TestScopeRepository.class),
                s.bean(MilestoneRepository.class), pin);
    }

    private void assertSpecMoveConflict(Scenario s, Rows realRows, AuthorId author, SpecId movedId, SpecId readAs,
            String targetProject) {
        Rows rows = new DelegatingRows(realRows) {
            @Override
            public boolean pinSpecInProject(SpecId id, ProjectId project) {
                return false;
            }

            @Override
            public Spec spec(SpecId id) {
                return Objects.equals(movedId, id) ? super.spec(readAs) : super.spec(id);
            }
        };
        assertThatThrownBy(() -> s.ctx().tx(() -> plannerWith(s, rows).acquireLocks(author, List.of(
                new BatchOpInput.Save("spec", Fields.of("project_id", targetProject), Scenario.REASON, movedId.value(), 1L)))))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                    assertThat(e.args()).containsExactly("spec", movedId.value());
                });
    }

    @Test
    @DisplayName("Planner handles blank, null, unknown, and prefix-fallback inputs across all batch operation types")
    void plannerHandlesDefensiveAndPrefixFallbackInputs(Scenario s) {
        SaveResult issue = s.newIssue("planner-edge-issue");
        SaveResult spec = s.newSpec("planner-edge-spec");
        SaveResult task = s.newTask("planner-edge-task");
        SaveResult crit = s.newCriterion("pe-1", "M1", "C1");
        BatchLockPlanner planner = s.bean(BatchLockPlanner.class);
        AuthorId author = AuthorId.of(Scenario.AUTHOR);
        ProjectId project = ProjectId.of(s.projectId());

        List<BatchOpInput> ops = List.of(
                // Save creates with null/blank fields, unknown/invalid project, explicit issue ID, blank ID
                new BatchOpInput.Save("unknown", null, Scenario.REASON, null, 0L),
                new BatchOpInput.Save("issue", null, Scenario.REASON, null, null),
                new BatchOpInput.Save("issue", Fields.of("project_id", ""), Scenario.REASON, "", 0L),
                new BatchOpInput.Save("issue", Fields.of("project_id", "bad project!"), Scenario.REASON, null, 0L),
                new BatchOpInput.Save("issue", Fields.of("project_id", "nonexistent"), Scenario.REASON, null, 0L),
                new BatchOpInput.Save("issue", Fields.of(s.issueFields("explicit-issue")), Scenario.REASON,
                        s.issueId(77), 0L),
                new BatchOpInput.Save("spec", Fields.of(s.specFields("no-id-spec")), Scenario.REASON, "  ", 0L),
                // Save edits with null/blank id, null fields, plain spec edit (not hierarchy), issue project mention
                new BatchOpInput.Save("issue", Fields.of("title", "x"), Scenario.REASON, null, 1L),
                new BatchOpInput.Save("issue", Fields.of("title", "x"), Scenario.REASON, "  ", 1L),
                new BatchOpInput.Save("spec", null, Scenario.REASON, spec.id(), 1L),
                new BatchOpInput.Save("spec", Fields.of("title", "plain"), Scenario.REASON, spec.id(), 1L),
                new BatchOpInput.Save("issue", Fields.of("project_id", s.projectId()), Scenario.REASON, issue.id(), 1L),
                // Transition defensive cases: unknown entity, blank/null ids, non-MERGED, invalid to, blank mergedInto
                new BatchOpInput.Transition("unknown", "x", 1L, "OPEN", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Transition("issue", null, 1L, "OPEN", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Transition("issue", "  ", 1L, "MERGED", Scenario.REASON, null, null, "  ", null),
                new BatchOpInput.Transition("issue", s.issueId(88), 1L, "MERGED", Scenario.REASON, null, null,
                        s.issueId(89), null),
                new BatchOpInput.Transition("issue", issue.id(), 1L, "NOT_A_STATE", Scenario.REASON, null, null,
                        null, null),
                new BatchOpInput.Transition("spec", s.specId(88), 1L, "ACTIVE", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Transition("task", s.taskId(88), 1L, "ACTIVE", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Transition("criterion", "MISSING-C", 1L, "ACTIVE", Scenario.REASON, null, null, null,
                        null),
                // Deliverable defensive cases
                new BatchOpInput.RecordDeliverable("unknown", "x", "code_change", Scenario.ref('a'), Scenario.REASON,
                        null, "s", null, null, null, null, null),
                new BatchOpInput.RecordDeliverable("issue", " ", "code_change", Scenario.ref('a'), Scenario.REASON,
                        null, "s", null, null, null, null, null),
                new BatchOpInput.RecordDeliverable("spec", s.specId(91), "code_change", Scenario.ref('a'),
                        Scenario.REASON, null, "s", null, null, null, null, null),
                new BatchOpInput.RecordDeliverable("task", s.taskId(91), "code_change", Scenario.ref('a'),
                        Scenario.REASON, null, "s", null, null, null, null, null),
                // RecordCase with null/blank/unknown issue
                new BatchOpInput.RecordCase(null, "obs", Scenario.REASON, null, null, null, null),
                new BatchOpInput.RecordCase("   ", "obs", Scenario.REASON, null, null, null, null),
                // Links with null/blank/invalid/nonexistent relation kinds, multiple valid relation kinds, prefix fallbacks
                new BatchOpInput.Link(null, issue.id(), task.id(), Scenario.REASON, false),
                new BatchOpInput.Link("  ", issue.id(), task.id(), Scenario.REASON, false),
                new BatchOpInput.Link("bad kind!", issue.id(), issue.id(), Scenario.REASON, false),
                new BatchOpInput.Link("not_in_catalog", issue.id(), issue.id(), Scenario.REASON, false),
                new BatchOpInput.Link("same_family", issue.id(), s.issueId(92), Scenario.REASON, false),
                new BatchOpInput.Link("caused_by", issue.id(), "not-an-issue", Scenario.REASON, false),
                new BatchOpInput.Link("blocks", issue.id(), "ZZZ-I-0001", Scenario.REASON, false),
                new BatchOpInput.Link("spec_task", "-S-0001", "-T-0001", Scenario.REASON, false),
                new BatchOpInput.Link("spec_task", "no-sep", "no-sep", Scenario.REASON, false),
                new BatchOpInput.Link("spec_task", "bad!code-S-0001", "bad!code-T-0001", Scenario.REASON, false),
                new BatchOpInput.Link("spec_task", "NOPE-S-0001", "NOPE-T-0001", Scenario.REASON, false),
                new BatchOpInput.Link("spec_task", s.specId(95), s.taskId(95), Scenario.REASON, false),
                new BatchOpInput.Link("criterion_task", " ", null, Scenario.REASON, false),
                new BatchOpInput.Link("criterion_issue", "MISSING-C-99", null, Scenario.REASON, false),
                new BatchOpInput.Link("criterion_spec", crit.id(), null, Scenario.REASON, false),
                // Correct with null & unknown history id
                new BatchOpInput.Correct(null, Scenario.REASON, null),
                new BatchOpInput.Correct(999_999_999L, Scenario.REASON, null),
                // Milestone with null/invalid projectId
                new BatchOpInput.Milestone(null, "1.0", Scenario.REASON, true, null, null, null),
                new BatchOpInput.Milestone("bad project!", "1.0", Scenario.REASON, true, null, null, null),
                // v17 test_case_milestone link, TestCaseSave, TestScope, and TestWaiver defensive cases
                new BatchOpInput.Link("test_case_milestone", " ", " ", Scenario.REASON, false),
                new BatchOpInput.Link("test_case_milestone", s.code() + "-TC-UNIT-0001", "M1", Scenario.REASON, false),
                new BatchOpInput.TestCaseSave(s.projectId(), null, null, "UNIT", "Title", "Purpose", null, null, null,
                        null, null, null, null, null, null, List.of("  "), List.of("1.0"), Scenario.REASON),
                new BatchOpInput.TestCaseSave(s.projectId(), s.code() + "-TC-UNIT-0001", 1L, null, "Title", null, null,
                        null, null, null, null, null, null, null, null, null, null, Scenario.REASON),
                new BatchOpInput.TestScope(s.projectId(), "task", task.id(), "add", null, "M1", "include", "glob", "*",
                        null, Scenario.REASON),
                new BatchOpInput.TestScope(s.projectId(), "task", task.id(), "remove", null, null, null, null, null, 1,
                        Scenario.REASON),
                new BatchOpInput.TestWaiver(s.projectId(), "request", "   ", null, null, "k", "FLAKY", null, null,
                        Scenario.REASON),
                new BatchOpInput.TestWaiver(s.projectId(), "request", null, "M1", null, "k", "FLAKY", null, null,
                        Scenario.REASON));

        BatchBuffer buffer = s.ctx().tx(() -> planner.acquireLocks(author, ops));

        assertThat(buffer.hasPinnedProject(project)).isTrue();
        assertThat(buffer.hasPinnedIssue(IssueId.of(issue.id()))).isTrue();
        assertThat(buffer.hasPinnedSpec(SpecId.of(spec.id()))).isTrue();
        assertThat(buffer.hasPinnedCriterion(CriterionId.of(crit.id()))).isTrue();
        assertThat(buffer.hasHeldRelationKind("blocks", CodeDirection.GIVEN)).isTrue();
        assertThat(buffer.hasHeldRelationKind("caused_by", CodeDirection.GIVEN)).isTrue();
        assertThat(buffer.hasHeldRelationKind("same_family", CodeDirection.CANONICAL)).isTrue();
        assertThat(buffer.hasHeldRelationKind("not_in_catalog", CodeDirection.CANONICAL)).isFalse();
        assertThat(buffer.isAuthorized(new Target(project, Scope.ISSUE_CREATE))).isTrue();
        assertThat(buffer.isAuthorized(new Target(project, Scope.SPEC_UPDATE))).isTrue();
        assertThat(buffer.isAuthorized(new Target(project, Scope.DELIVERABLE_ADD))).isTrue();
        assertThat(buffer.isAuthorized(new Target(project, Scope.DELIVERABLE_EDIT))).isTrue();
    }

    @Test
    @DisplayName("Planner ends the batch as NOT_FOUND, before any op writes, when an op names a milestone id that the project does not have: a test summary that cannot be pinned is no pin")
    void plannerRefusesAMilestoneIdThatDoesNotExist(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "test_scope");
        BatchLockPlanner planner = s.bean(BatchLockPlanner.class);
        List<BatchOpInput> ops = List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", "no-such-ms", null,
                null, "k", "FLAKY", null, null, Scenario.REASON));

        assertThatThrownBy(() -> s.ctx().tx(() -> planner.acquireLocks(AuthorId.of(Scenario.AUTHOR), ops)))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("milestone", "no-such-ms");
                });
    }

    /** One operation of each kind that names a milestone by its id. */
    private static List<BatchOpInput> opsNaming(Scenario s, String milestoneId) {
        return List.of(
                new BatchOpInput.TestWaiver(s.projectId(), "request", milestoneId, null, null, "k", "FLAKY", null, null,
                        Scenario.REASON),
                new BatchOpInput.TestScope(s.projectId(), "task", s.taskId(1), "add", milestoneId, null, "include", "glob",
                        "*", null, Scenario.REASON),
                new BatchOpInput.TestCaseSave(s.projectId(), null, null, "UNIT", "Title", "Purpose", null, null, null,
                        null, null, null, null, null, null, List.of(milestoneId), null, Scenario.REASON),
                new BatchOpInput.Milestone(s.projectId(), "renamed", Scenario.REASON, false, milestoneId, null, null, null,
                        null, null, null),
                new BatchOpInput.Milestone(s.projectId(), null, Scenario.REASON, false, milestoneId, null, null,
                        new BatchOpInput.MilestoneItems(null, null, List.of(s.taskId(1))), null, null, null));
    }

    @Test
    @DisplayName("An op without its grant is refused with the same answer whether the milestone it names exists or not, and the planner pins nothing for it")
    void anOpWithoutItsGrantDoesNotTellWhetherItsMilestoneExists(Scenario s) {
        s.newTask("scoped");
        s.ensureMilestone("hidden");
        String existing = s.bean(MilestoneRepository.class).find(s.projectId(), "hidden").orElseThrow().id();
        List<BatchOpInput> onExisting = opsNaming(s, existing);
        List<BatchOpInput> onMissing = opsNaming(s, "no-such-ms");
        TestMilestonePin pin = org.mockito.Mockito.mock(TestMilestonePin.class);

        for (int i = 0; i < onExisting.size(); i++) {
            TrustException found = refusal(s, onExisting.get(i));
            TrustException missing = refusal(s, onMissing.get(i));
            assertThat(found.code()).as("op %d", i).isEqualTo(TrustCode.SESSION_NOT_GRANTED);
            assertThat(missing.code()).as("op %d", i).isEqualTo(TrustCode.SESSION_NOT_GRANTED);
            assertThat(missing.args()).as("op %d", i).isEqualTo(found.args());
            assertThat(missing.details()).as("op %d", i).isEqualTo(found.details());
        }
        s.ctx().tx(() -> plannerPinning(s, pin).acquireLocks(AuthorId.of(Scenario.NOGRANT), onExisting));
        s.ctx().tx(() -> plannerPinning(s, pin).acquireLocks(AuthorId.of(Scenario.NOGRANT), onMissing));
        org.mockito.Mockito.verifyNoInteractions(pin);
    }

    private static TrustException refusal(Scenario s, BatchOpInput op) {
        return org.assertj.core.api.Assertions.catchThrowableOfType(TrustException.class,
                () -> s.bean(BatchService.class).batch(Scenario.NOGRANT, Scenario.uuid(), List.of(op)));
    }

    @Test
    @DisplayName("An op of a granted project next to an op of a project without a grant pins only the milestone of the granted project")
    void plannerPinsOnlyTheMilestonesOfGrantedProjects(Scenario s) {
        String other = s.otherProject();
        s.bean(MilestoneService.class).add(other, "foreign", null);
        s.ensureMilestone("own");
        s.grant(Scenario.AUTHOR, s.projectId(), "test_scope");
        String own = s.bean(MilestoneRepository.class).find(s.projectId(), "own").orElseThrow().id();
        String foreign = s.bean(MilestoneRepository.class).find(other, "foreign").orElseThrow().id();
        TestMilestonePin pin = org.mockito.Mockito.mock(TestMilestonePin.class);

        s.ctx().tx(() -> plannerPinning(s, pin).acquireLocks(AuthorId.of(Scenario.AUTHOR), List.of(
                new BatchOpInput.TestWaiver(other, "request", foreign, null, null, "k", "FLAKY", null, null, Scenario.REASON),
                new BatchOpInput.TestWaiver(s.projectId(), "request", own, null, null, "k", "FLAKY", null, null,
                        Scenario.REASON))));

        org.mockito.Mockito.verify(pin).pin(s.projectId(), own);
        org.mockito.Mockito.verifyNoMoreInteractions(pin);
    }

    @Test
    @DisplayName("A milestone that an op renames is pinned in canonical order with the others, although a later op names it by the new name that no milestone has yet")
    void plannerPinsARenamedMilestoneInCanonicalOrder(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update", "test_scope");
        s.ensureMilestone("one");
        s.ensureMilestone("two");
        MilestoneRepository milestones = s.bean(MilestoneRepository.class);
        List<String> sorted = java.util.stream.Stream.of("one", "two")
                .map(name -> milestones.find(s.projectId(), name).orElseThrow().id()).sorted().toList();
        TestMilestonePin pin = org.mockito.Mockito.mock(TestMilestonePin.class);

        s.ctx().tx(() -> plannerPinning(s, pin).acquireLocks(AuthorId.of(Scenario.AUTHOR), List.of(
                new BatchOpInput.Milestone(s.projectId(), "new-name", Scenario.REASON, false, sorted.getFirst(), null, null,
                        null, null, null, null),
                new BatchOpInput.TestWaiver(s.projectId(), "request", sorted.getLast(), null, null, "k", "FLAKY", null, null,
                        Scenario.REASON),
                new BatchOpInput.TestWaiver(s.projectId(), "request", null, "new-name", null, "k", "FLAKY", null, null,
                        Scenario.REASON))));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(pin);
        order.verify(pin).pin(s.projectId(), sorted.getFirst());
        order.verify(pin).pin(s.projectId(), sorted.getLast());
        order.verifyNoMoreInteractions();
    }

    @Test
    @DisplayName("The milestone in which an op creates a task is pinned when a later op scopes a task without naming a milestone")
    void plannerPinsTheMilestoneOfACreatedTaskThatALaterOpScopes(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "test_scope");
        s.ensureMilestone("target");
        String target = s.bean(MilestoneRepository.class).find(s.projectId(), "target").orElseThrow().id();
        TestMilestonePin pin = org.mockito.Mockito.mock(TestMilestonePin.class);
        String task = s.taskId(41);

        s.ctx().tx(() -> plannerPinning(s, pin).acquireLocks(AuthorId.of(Scenario.AUTHOR), List.of(
                new BatchOpInput.Save("task", Fields.of(s.taskFields("created in the batch")), Scenario.REASON, task, 0L,
                        "target", null),
                new BatchOpInput.TestScope(s.projectId(), "task", task, "add", null, null, "include", "glob", "*", null,
                        Scenario.REASON))));

        org.mockito.Mockito.verify(pin).pin(s.projectId(), target);
        org.mockito.Mockito.verifyNoMoreInteractions(pin);
    }

    @Test
    @DisplayName("Tier 9 planner pins exact (project, milestone) keys in ascending order across all v17 ops including milestone-omitted test_scope")
    void plannerPinsTier9MilestonesInCanonicalOrderAcrossAllV17Ops(Scenario s) {
        s.bean(org.veridger.application.admin.ProjectAttributeService.class).set(s.projectId(),
                List.of(new org.veridger.domain.model.ProjectAttrInput("test_cases", List.of("Y"), null)),
                null, org.veridger.testing.TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, s.projectId(), "task", "test_sync", "test_scope", "test_upload");
        s.ensureMilestone("1.0");
        s.ensureMilestone("2.0");
        s.ensureMilestone("3.0");
        var msList = s.bean(org.veridger.application.admin.MilestoneService.class).list(s.projectId(), true);
        String m1 = msList.stream().filter(m -> "1.0".equals(m.name())).findFirst().orElseThrow().id();
        String m2 = msList.stream().filter(m -> "2.0".equals(m.name())).findFirst().orElseThrow().id();
        String m3 = msList.stream().filter(m -> "3.0".equals(m.name())).findFirst().orElseThrow().id();

        // Create a task assigned only to milestone "3.0" (so milestone-omitted test_scope must resolve m3!)
        SaveResult scopedTask = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(),
                "task", null, 0L, Fields.of(s.taskFields("omitted-ms-task")), Scenario.REASON, "3.0"));
        // Create a case linked to m2
        var createdCase = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Tier9 Case", "Verify Tier 9 pin order",
                null, null, null, null, "t9::c1", "junit", null, null, null, List.of(m2), null, Scenario.REASON));

        TestMilestonePin spyPin = org.mockito.Mockito.mock(TestMilestonePin.class);
        BatchLockPlanner planner = plannerPinning(s, spyPin);

        // Intentionally submit ops referencing milestones in reverse / mixed order: m3 (omitted on test_scope), m2 (edit), m1 (link + waiver by name)
        List<BatchOpInput> ops = List.of(
                new BatchOpInput.TestScope(s.projectId(), "task", scopedTask.id(), "add", null, null, "include",
                        "prefix", "t9::", null, Scenario.REASON),
                new BatchOpInput.TestCaseSave(s.projectId(), createdCase.id(), createdCase.version(), null,
                        "Tier9 Case Edited", null, null, null, null, null, null, null, null, null, null, null, null,
                        Scenario.REASON),
                new BatchOpInput.Link("test_case_milestone", createdCase.id(), m1, Scenario.REASON, false),
                new BatchOpInput.TestWaiver(s.projectId(), "request", null, "1.0", createdCase.id(), null, "NOT_RUN",
                        null, null, Scenario.REASON));

        s.ctx().tx(() -> planner.acquireLocks(AuthorId.of(Scenario.AUTHOR), ops));

        List<String> expectedSorted = java.util.stream.Stream.of(m1, m2, m3).sorted().toList();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(spyPin);
        for (String msId : expectedSorted) {
            order.verify(spyPin).pin(s.projectId(), msId);
        }
        order.verifyNoMoreInteractions();
    }

    @Test
    @DisplayName("Planner pins milestone items of three linkable types while skipping other projects and mismatched entity types")
    void plannerDiscoversMilestoneItemsAndFiltersProjectAndEntity(Scenario s) {
        String p2 = s.otherProject();
        s.grant(Scenario.AUTHOR, p2, "issue", "spec", "task", "milestone_create", "milestone_update");
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create", "milestone_update");

        SaveResult issue = s.newIssue("ver-issue");
        SaveResult spec = s.newSpec("ver-spec");
        SaveResult task = s.newTask("ver-task");

        // Create a task with the exact same ID as an issue in the same project to test entity-type filtering
        SaveResult sharedIdIssue = s.newIssue("shared-id-issue");
        SaveResult sharedIdTask = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("task", sharedIdIssue.id(), s.taskFields("shared-id-task")));

        // Create an issue in another project p2
        Map<String, String> p2Fields = s.issueFields("other-project-issue");
        p2Fields.put("project_id", p2);
        SaveResult p2Issue = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, p2Fields));

        BatchLockPlanner planner = s.bean(BatchLockPlanner.class);
        AuthorId author = AuthorId.of(Scenario.AUTHOR);
        BatchOpInput.Milestone milestoneOp = new BatchOpInput.Milestone(s.projectId(), "2.0.0",
                Scenario.REASON, true, "Release 2.0",
                new BatchOpInput.MilestoneItems(List.of(issue.id(), p2Issue.id()), List.of(spec.id()),
                        List.of(task.id(), sharedIdTask.id())),
                null);

        BatchBuffer buffer = s.ctx().tx(() -> planner.acquireLocks(author, List.of(milestoneOp)));
        assertThat(buffer.hasPinnedProject(ProjectId.of(s.projectId()))).isTrue();
        assertThat(buffer.hasPinnedIssue(IssueId.of(issue.id()))).isTrue();
        assertThat(buffer.hasPinnedSpec(SpecId.of(spec.id()))).isTrue();
        assertThat(buffer.hasPinnedTask(TaskId.of(task.id()))).isTrue();
        assertThat(buffer.hasPinnedTask(TaskId.of(sharedIdTask.id()))).isTrue();
        // Other-project issue and unselected entity sharing the task's ID must not be pinned
        assertThat(buffer.hasPinnedIssue(IssueId.of(p2Issue.id()))).isFalse();
        assertThat(buffer.hasPinnedIssue(IssueId.of(sharedIdIssue.id()))).isFalse();

        // Execute end-to-end batch with Milestone linking all 3 linkable entity kinds
        BatchResult batchResult = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Milestone(s.projectId(), "2.0.0", Scenario.REASON, true, "Release 2.0",
                        new BatchOpInput.MilestoneItems(List.of(issue.id()), List.of(spec.id()), List.of(task.id())),
                        null)));
        assertThat(batchResult.results().getFirst()).isInstanceOfSatisfying(MilestoneResult.class, r -> {
            assertThat(r.created()).isTrue();
            assertThat(r.linked()).isEqualTo(3);
        });
        assertThat(s.bean(MilestoneService.class).list(s.projectId())).extracting(MilestoneService.Milestone::name)
                .contains("2.0.0");
    }

    @Test
    @DisplayName("Batch moving free-text spec, task, and criterion to another project updates destination grant targets")
    void batchMoveSpecTaskCriterionUpdatesProjectTargets(Scenario s) {
        String p2 = s.otherProject();
        s.bean(MilestoneService.class).add(p2, "M1", null);
        s.grant(Scenario.AUTHOR, p2, "spec", "task", "issue");

        SaveResult freeSpec = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":FREE-BM-SPEC", s.specFields("movable-spec")));
        SaveResult freeTask = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("task", s.code() + ":FREE-BM-TASK", s.taskFields("movable-task")));
        SaveResult crit = s.newCriterion("bm-1", "M1", "C1");

        BatchResult moved = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Save("spec", Fields.of("project_id", p2), Scenario.REASON, freeSpec.id(), 1L),
                new BatchOpInput.Save("task", Fields.of("project_id", p2), Scenario.REASON, freeTask.id(), 1L),
                new BatchOpInput.Save("criterion", Fields.of("project_id", p2), Scenario.REASON, crit.id(), 1L),
                new BatchOpInput.Link("spec_task", freeSpec.id(), freeTask.id(), Scenario.REASON, false),
                new BatchOpInput.Link("criterion_spec", crit.id(), freeSpec.id(), Scenario.REASON, false)));

        assertThat(moved.count()).isEqualTo(5);
        assertThat(s.spec(freeSpec.id()).projectId().value()).isEqualTo(p2);
        assertThat(s.task(freeTask.id()).projectId().value()).isEqualTo(p2);
        assertThat(s.criterion(crit.id()).projectId().value()).isEqualTo(p2);
    }

    @Test
    @DisplayName("a batch rename by the milestone id to a name with Unicode white space around it stores the stripped name, which its criterion then reads, and pins no criterion (a criterion keeps only the milestone id); a change by the name with such white space finds the milestone by the stripped name")
    void renameWithUnicodeWhiteSpaceRenamesTheMilestoneWithoutPinningItsCriteria(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        SaveResult crit = s.newCriterion("ws-1", "M-WS", "C1");
        String milestoneId = s.criterion(crit.id()).milestoneId();
        BatchOpInput.Milestone rename = new BatchOpInput.Milestone(s.projectId(), "　M-WS-NEW ", Scenario.REASON,
                false, milestoneId, null, null, null, null, null, null);

        BatchBuffer buffer = s.ctx().tx(() -> s.bean(BatchLockPlanner.class).acquireLocks(AuthorId.of(Scenario.AUTHOR),
                List.of(rename)));
        assertThat(buffer.hasPinnedCriterion(CriterionId.of(crit.id())))
                .as("a rename writes no criterion row, so the planner pins none").isFalse();

        // the operation reads the new name by the rule of the name and renames the milestone the criterion refers to
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(rename));
        assertThat(s.criterionMilestone(crit.id())).isEqualTo("M-WS-NEW");

        // a change by the name with that white space around it reaches the milestone and pins nothing either
        BatchOpInput.Milestone same = new BatchOpInput.Milestone(s.projectId(), " M-WS-NEW　", Scenario.REASON,
                false, "described", null, null);
        BatchBuffer unchanged = s.ctx().tx(() -> s.bean(BatchLockPlanner.class).acquireLocks(
                AuthorId.of(Scenario.AUTHOR), List.of(same)));
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(same));
        assertThat(s.bean(org.veridger.database.repository.MilestoneRepository.class).findById(s.projectId(),
                milestoneId).orElseThrow().description()).isEqualTo("described");
        assertThat(unchanged.hasPinnedCriterion(CriterionId.of(crit.id()))).isFalse();
    }

    @Test
    @DisplayName("Planner handles pinIssue miss and hierarchy spec concurrent move retry or conflict")
    void plannerHandlesConcurrentSpecMoveAndPinIssueMiss(Scenario s) {
        String p2 = s.otherProject();
        String p3 = s.otherProject();
        s.grant(Scenario.AUTHOR, p2, "spec");
        s.grant(Scenario.AUTHOR, p3, "spec");

        SaveResult issue = s.newIssue("pin-miss-issue");
        SaveResult specP1 = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":HIER-P1", s.specFields("in-p1")));
        Map<String, String> p2Fields = s.specFields("in-p2");
        p2Fields.put("project_id", p2);
        SaveResult specP2 = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":HIER-P2", p2Fields));
        Map<String, String> p3Fields = s.specFields("in-p3");
        p3Fields.put("project_id", p3);
        SaveResult specP3 = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":HIER-P3", p3Fields));

        Rows realRows = s.bean(Rows.class);
        AuthorId author = AuthorId.of(Scenario.AUTHOR);
        SpecId specP1Id = SpecId.of(specP1.id());
        SpecId specP2Id = SpecId.of(specP2.id());
        SpecId specP3Id = SpecId.of(specP3.id());

        // 1. pinIssue returns false -> issue is skipped from issueProjects without crashing
        Rows missingPinIssueRows = new DelegatingRows(realRows) {
            @Override
            public boolean pinIssue(IssueId id) {
                return false;
            }
        };
        BatchBuffer missBuf = s.ctx().tx(() -> plannerWith(s, missingPinIssueRows).acquireLocks(author, List.of(
                new BatchOpInput.RecordCase(issue.id(), "obs", Scenario.REASON, null, null, null, null))));
        assertThat(missBuf.hasPinnedIssue(IssueId.of(issue.id()))).isTrue();

        // 2. Hierarchy spec moved to p2 which IS in projectIds, and second pinSpecInProject(s, p2) succeeds
        AtomicInteger calls = new AtomicInteger();
        Rows movedToLockedProjectRows = new DelegatingRows(realRows) {
            @Override
            public boolean pinSpecInProject(SpecId id, ProjectId project) {
                return calls.incrementAndGet() > 1;
            }

            @Override
            public Spec spec(SpecId id) {
                return Objects.equals(specP1Id, id) ? super.spec(specP2Id) : super.spec(id);
            }
        };
        BatchBuffer retryOk = s.ctx().tx(() -> plannerWith(s, movedToLockedProjectRows).acquireLocks(author, List.of(
                new BatchOpInput.Save("spec", Fields.of("project_id", p2), Scenario.REASON, specP1.id(), 1L))));
        assertThat(retryOk.hasPinnedSpec(specP1Id)).isTrue();
        assertThat(retryOk.isAuthorized(new Target(ProjectId.of(p2), Scope.SPEC_UPDATE))).isTrue();

        // 3. Hierarchy spec moved to p3 which is NOT in projectIds -> CONCURRENT_MODIFICATION
        assertSpecMoveConflict(s, realRows, author, specP1Id, specP3Id, p2);

        // 4. Hierarchy spec moved to p2 (which IS in projectIds) but second pinSpecInProject also fails -> CONCURRENT_MODIFICATION
        assertSpecMoveConflict(s, realRows, author, specP1Id, specP2Id, p2);
    }

    @Test
    @DisplayName("Planner pre-pins implicit item milestones for TestScope ops omitting milestone in canonical ascending order")
    void plannerPrePinsImplicitMilestonesForTestScopeInOrder(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "test_scope");
        s.ensureMilestone("ms-a");
        s.ensureMilestone("ms-b");
        String msA = s.bean(MilestoneRepository.class).find(s.projectId(), "ms-a").orElseThrow().id();
        String msB = s.bean(MilestoneRepository.class).find(s.projectId(), "ms-b").orElseThrow().id();
        SaveResult taskA = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task",
                null, 0L, Fields.of(s.taskFields("implicit-ms-task-a")), Scenario.REASON, "ms-a"));
        SaveResult taskB = s.newTask("explicit-ms-task-b");

        List<String> pinnedOrder = new java.util.ArrayList<>();
        TestMilestonePin realPin = s.bean(TestMilestonePin.class);
        TestMilestonePin recordingPin = new TestMilestonePin(s.ctx().jdbc(), s.bean(SqlBuilder.class)) {
            @Override
            public void pin(String projectId, String milestoneId) {
                pinnedOrder.add(projectId + ":" + milestoneId);
                realPin.pin(projectId, milestoneId);
            }
        };
        BatchLockPlanner planner = plannerPinning(s, recordingPin);

        // Pass msB explicitly first, and taskA without milestone (resolves implicitly to msA) second
        List<BatchOpInput> ops = List.of(
                new BatchOpInput.TestScope(s.projectId(), "task", taskB.id(), "add", msB, null, "INCLUDE", "GLOB", "*",
                        null, Scenario.REASON),
                new BatchOpInput.TestScope(s.projectId(), "task", taskA.id(), "add", null, null, "INCLUDE", "GLOB", "*",
                        null, Scenario.REASON));
        s.ctx().tx(() -> planner.acquireLocks(AuthorId.of(Scenario.AUTHOR), ops));

        List<String> expectedSorted = java.util.stream.Stream.of(msA, msB)
                .sorted()
                .map(id -> s.projectId() + ":" + id)
                .toList();
        assertThat(pinnedOrder).containsExactlyElementsOf(expectedSorted);
    }
}
