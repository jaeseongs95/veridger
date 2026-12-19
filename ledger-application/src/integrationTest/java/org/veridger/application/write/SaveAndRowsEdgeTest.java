// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.Change;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.testing.TestOwners;

/**
 * Edge, hierarchy-move, project-version, and optimistic-locking tests for {@link SaveOperation} and {@link Rows}.
 */
@LedgerServiceTest
class SaveAndRowsEdgeTest {

    private static class DelegatingRows extends Rows {

        private final Rows delegate;

        DelegatingRows(Rows delegate) {
            super(null, null, null, null, null, null);
            this.delegate = delegate;
        }

        @Override
        public Project project(ProjectId id) {
            return delegate.project(id);
        }

        @Override
        public Spec spec(SpecId id) {
            return delegate.spec(id);
        }

        @Override
        public Optional<Spec> findSpec(SpecId id) {
            return delegate.findSpec(id);
        }

        @Override
        public void pinProject(ProjectId id) {
            delegate.pinProject(id);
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
        public Spec specForWrite(SpecId id, Long expectedVersion) {
            return delegate.specForWrite(id, expectedVersion);
        }

        @Override
        public Spec saveSpec(Spec after) {
            return delegate.saveSpec(after);
        }
    }

    /**
     * Rows whose first {@code pinSpecInProject} fails as a concurrent move would and whose later ones succeed; after the
     * failure the spec {@code moved} reads as the spec {@code readAs} (it was moved meanwhile).
     */
    private static Rows pinFailsOnceThenSpecReadsAs(Rows real, SpecId moved, SpecId readAs) {
        AtomicBoolean failedOnce = new AtomicBoolean();
        return new DelegatingRows(real) {
            @Override
            public boolean pinSpecInProject(SpecId id, ProjectId project) {
                return failedOnce.getAndSet(true);
            }

            @Override
            public Spec spec(SpecId id) {
                return failedOnce.get() && Objects.equals(moved, id) ? super.spec(readAs) : super.spec(id);
            }
        };
    }

    /**
     * Rows whose every {@code pinSpecInProject} fails as a concurrent move would; after the first failure the spec
     * {@code moved} reads as the spec {@code readAs}.
     */
    private static Rows pinAlwaysFailsThenSpecReadsAs(Rows real, SpecId moved, SpecId readAs) {
        AtomicInteger attempts = new AtomicInteger();
        return new DelegatingRows(real) {
            @Override
            public boolean pinSpecInProject(SpecId id, ProjectId project) {
                attempts.incrementAndGet();
                return false;
            }

            @Override
            public Spec spec(SpecId id) {
                return attempts.get() > 0 && Objects.equals(moved, id) ? super.spec(readAs) : super.spec(id);
            }
        };
    }

    private SaveOperation saveOperationWith(Scenario s, Rows customRows) {
        return new SaveOperation(s.bean(WriteGate.class), s.bean(ReceiptService.class), s.bean(EntityEditors.class),
                customRows, s.bean(CodeRules.class), s.bean(IssueRepository.class), s.bean(SpecRepository.class),
                s.bean(TaskRepository.class), s.bean(CriterionRepository.class), s.bean(IdAllocator.class),
                s.bean(HistoryWriter.class), s.ctx().clock(), s.bean(MilestoneRepository.class),
                s.bean(org.veridger.application.admin.MilestoneRefs.class));
    }

    @Test
    @DisplayName("Save creates an issue, spec and task with the ids the counter issues and runs no existence query for them")
    void issuedIdsRunNoExistenceQuery(Scenario s) {
        IssueRepository issues = mock(IssueRepository.class, delegatesTo(s.bean(IssueRepository.class)));
        SpecRepository specs = mock(SpecRepository.class, delegatesTo(s.bean(SpecRepository.class)));
        TaskRepository tasks = mock(TaskRepository.class, delegatesTo(s.bean(TaskRepository.class)));
        SaveOperation operation = new SaveOperation(s.bean(WriteGate.class), s.bean(ReceiptService.class),
                s.bean(EntityEditors.class), s.bean(Rows.class), s.bean(CodeRules.class), issues, specs, tasks,
                s.bean(CriterionRepository.class), s.bean(IdAllocator.class), s.bean(HistoryWriter.class),
                s.ctx().clock(), s.bean(MilestoneRepository.class),
                s.bean(org.veridger.application.admin.MilestoneRefs.class));

        SaveResult issue = s.ctx().tx(() -> operation.run(Scenario.AUTHOR, Channel.AUTHOR,
                s.create("issue", null, s.issueFields("issued"))));
        SaveResult spec = s.ctx().tx(() -> operation.run(Scenario.AUTHOR, Channel.AUTHOR,
                s.create("spec", null, s.specFields("issued"))));
        SaveResult task = s.ctx().tx(() -> operation.run(Scenario.AUTHOR, Channel.AUTHOR,
                s.create("task", null, s.taskFields("issued"))));

        assertThat(List.of(issue.id(), spec.id(), task.id())).containsExactly(s.issueId(1), s.specId(1), s.taskId(1));
        verify(issues, never()).existsById(any());
        verify(specs, never()).findByIdKey(any());
        verify(tasks, never()).findByIdKey(any());
    }

    @Test
    @DisplayName("Save validates expected_version, missing project_id, milestone on edit, and links milestones on author and admin create")
    void saveValidationAndMilestoneCreationPaths(Scenario s) {
        SaveService saves = s.bean(SaveService.class);
        MilestoneService milestoneService = s.bean(MilestoneService.class);

        // Negative expected_version -> MUST_NOT_BE_NEGATIVE
        LedgerException negVersion = Expect.failure(() -> saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, -1L, Fields.of(s.issueFields("neg")), Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(negVersion).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_NEGATIVE);

        // Create with missing/blank project_id -> REQUIRED
        Map<String, String> noProject = s.issueFields("no-proj");
        noProject.remove("project_id");
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("issue", null, noProject)),
                ValidationCode.VALIDATION_FAILED);
        Map<String, String> blankProject = s.issueFields("blank-proj");
        blankProject.put("project_id", "   ");
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("issue", null, blankProject)),
                ValidationCode.VALIDATION_FAILED);

        // Create with nonexistent milestone -> NOT_FOUND
        Expect.fails(() -> saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("missing-ver")), Scenario.REASON, "v9.9.9")), LookupCode.NOT_FOUND);

        // Add real milestone and test both Channel.AUTHOR and Channel.ADMIN (via createForMilestone)
        milestoneService.add(s.projectId(), "v1.0.0", "Initial release");

        SaveResult authorCreated = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("author-versioned")), Scenario.REASON, "v1.0.0"));
        assertThat(s.changes(authorCreated.historyId()).entries())
                .containsEntry("milestone", new Change(null, "v1.0.0"));

        SaveResult adminCreated = saves.createForMilestone(TestOwners.OWNER, new SaveCommand(Scenario.uuid(), "spec",
                null, 0L, Fields.of(s.specFields("admin-versioned")), Scenario.REASON, "v1.0.0"), "v1.0.0");
        assertThat(s.changes(adminCreated.historyId()).entries())
                .containsEntry("milestone", new Change(null, "v1.0.0"));

        // milestone on edit is refused on both SaveService.save and SaveService.createForMilestone
        LedgerException editWithVer = Expect.failure(() -> saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", authorCreated.id(), 1L, Fields.of("title", "new"),
                        Scenario.REASON, "v1.0.0")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(editWithVer).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        Expect.fails(() -> saves.createForMilestone(TestOwners.OWNER, new SaveCommand(Scenario.uuid(), "issue",
                authorCreated.id(), 1L, Fields.of("title", "new"), Scenario.REASON, "v1.0.0"), "v1.0.0"),
                ValidationCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("Save checks explicit spec ID canonical/ahead/duplicate rules, refuses an issued ID a planted row holds, issue code clearing, and criterion/task moves")
    void saveExplicitSpecIdsIssueCodeClearingAndMoves(Scenario s) {
        SaveService saves = s.bean(SaveService.class);
        String other = s.otherProject();
        s.bean(MilestoneService.class).add(other, "M1", null);
        s.grant(Scenario.AUTHOR, other, "spec", "task", "issue");

        // Explicit spec IDs: canonical, positive, ahead, duplicate, and valid next
        SaveResult spec1 = s.newSpec("spec-1");
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("spec", s.code() + "-S-0000", s.specFields("zero"))),
                ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("spec", s.code() + "-S-2", s.specFields("non-can"))),
                ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("spec", spec1.id(), s.specFields("dup"))),
                ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("spec", s.specId(5), s.specFields("ahead"))),
                ValidationCode.ID_NUMBER_AHEAD);
        SaveResult spec2 = saves.save(Scenario.AUTHOR, s.create("spec", s.specId(2), s.specFields("explicit-next")));
        assertThat(spec2.id()).isEqualTo(s.specId(2));

        // An issued issue or spec ID that a row planted ahead of the counter holds is an integrity failure: no number is skipped
        s.newIssue("i1");
        IssueFields plantedIssueFields = IssueFields.of(Patch.set(s.projectId()), Patch.set("planted"),
                Patch.set("ARC"), Patch.set("P2"), Patch.set("s"), Patch.set("r"), Patch.absent());
        SpecFields plantedSpecFields = SpecFields.of(Patch.set(s.projectId()), Patch.absent(), Patch.set("planted-s"),
                Patch.set("sum"), Patch.set("ac"), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent());
        s.ctx().tx(() -> ScopedValue.where(ActorScope.CURRENT, AuthorId.OWNER).call(() -> {
            s.bean(IssueRepository.class)
                    .save(Issue.open(IssueId.of(s.issueId(2)), plantedIssueFields, s.ctx().clock().instant()));
            s.bean(SpecRepository.class)
                    .save(Spec.create(SpecId.of(s.specId(3)), plantedSpecFields, s.ctx().clock().instant()));
            return null;
        }));
        long history = s.count("SELECT COUNT(*) FROM history");
        long issues = s.count("SELECT COUNT(*) FROM issue WHERE project_id = ?", s.projectId());
        long specs = s.count("SELECT COUNT(*) FROM spec WHERE project_id = ?", s.projectId());
        LedgerException issueBehind = Expect.failure(() -> s.newIssue("behind-2"), InfrastructureCode.INTEGRITY_VIOLATION);
        assertThat(issueBehind.args().getFirst()).contains("issue " + s.issueId(2), s.code());
        LedgerException specBehind = Expect.failure(() -> s.newSpec("behind-3"), InfrastructureCode.INTEGRITY_VIOLATION);
        assertThat(specBehind.args().getFirst()).contains("spec " + s.specId(3), s.code());
        assertThat(s.count("SELECT COUNT(*) FROM issue WHERE project_id = ?", s.projectId())).isEqualTo(issues);
        assertThat(s.count("SELECT COUNT(*) FROM spec WHERE project_id = ?", s.projectId())).isEqualTo(specs);
        assertThat(s.count("SELECT COUNT(*) FROM history")).isEqualTo(history);
        assertThat(s.issue(s.issueId(2)).title()).isEqualTo("planted");
        assertThat(s.count("SELECT next_issue_no FROM project WHERE id = ?", s.projectId())).as("rolled back").isEqualTo(1);
        assertThat(s.count("SELECT next_spec_no FROM project WHERE id = ?", s.projectId())).as("rolled back").isEqualTo(2);
        // the operator moves the counters past the planted rows; the next issued ids follow them
        s.ctx().jdbc().sql("UPDATE project SET next_issue_no = 2, next_spec_no = 3 WHERE id = ?").param(s.projectId())
                .update();
        assertThat(s.newIssue("after-repair").id()).isEqualTo(s.issueId(3));
        assertThat(s.newSpec("after-repair").id()).isEqualTo(s.specId(4));

        // Clearing category or severity on issue edit fails CODE_REQUIRED before NOTHING_CHANGES
        SaveResult issue = s.newIssue("clear-code");
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("issue", issue.id(), 1, Map.of("category", ""))),
                ValidationCode.CODE_REQUIRED);
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("issue", issue.id(), 1, Map.of("severity", ""))),
                ValidationCode.CODE_REQUIRED);

        // Moving free-text task and criterion across projects, plus criterion duplicate milestone/code on edit
        SaveResult freeTask = saves.save(Scenario.AUTHOR,
                s.create("task", s.code() + ":FREE-TASK", s.taskFields("movable-task")));
        SaveResult movedTask = saves.save(Scenario.AUTHOR,
                s.edit("task", freeTask.id(), 1, Map.of("project_id", other)));
        assertThat(movedTask.version()).isEqualTo(2);
        assertThat(s.task(freeTask.id()).projectId().value()).isEqualTo(other);
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("task", freeTask.id(), 2, Map.of("title", "movable-task"))),
                TransitionCode.NOTHING_CHANGES);

        SaveResult c1 = s.newCriterion("mv-1", "M1", "CODE-A");
        SaveResult c2 = s.newCriterion("mv-2", "M1", "CODE-B");
        // Colliding edit on milestone_name/code -> DUPLICATE_KEY
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("criterion", c2.id(), 1, Map.of("code", "CODE-A"))),
                ConflictCode.DUPLICATE_KEY);
        // Non-colliding code edit and cross-project move succeed
        assertThat(saves.save(Scenario.AUTHOR, s.edit("criterion", c2.id(), 1, Map.of("code", "CODE-C"))).version())
                .isEqualTo(2);
        assertThat(saves.save(Scenario.AUTHOR, s.edit("criterion", c1.id(), 1, Map.of("project_id", other))).version())
                .isEqualTo(2);
        assertThat(s.criterion(c1.id()).projectId().value()).isEqualTo(other);
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("criterion", c1.id(), 2, Map.of("project_id", other))),
                TransitionCode.NOTHING_CHANGES);
        // Edit with unknown destination project fails NOT_FOUND
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("criterion", c1.id(), 2, Map.of("project_id", "nope"))),
                LookupCode.NOT_FOUND);
        // Criterion create with blank explicit id fails REQUIRED_FOR_CRITERION
        Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("criterion", "   ", s.criterionFields("M2", "C9"))),
                ValidationCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("Spec hierarchy move locks projects in both canonical directions and handles concurrent move retries")
    void specHierarchyMoveOrderingAndConcurrentPinRetries(Scenario s) {
        List<ProjectId> ordered = new ArrayList<>(List.of(ProjectId.of(s.projectId()),
                ProjectId.of(s.otherProject()), ProjectId.of(s.otherProject())));
        ordered.sort(LockOrder.PROJECT);
        String low = ordered.get(0).value();
        String mid = ordered.get(1).value();
        String high = ordered.get(2).value();
        for (String proj : List.of(low, mid, high)) {
            s.grant(Scenario.AUTHOR, proj, "spec");
        }

        SaveService saves = s.bean(SaveService.class);
        Map<String, String> lowFields = s.specFields("spec-low");
        lowFields.put("project_id", low);
        Map<String, String> midFields = s.specFields("spec-mid");
        midFields.put("project_id", mid);
        Map<String, String> highFields = s.specFields("spec-high");
        highFields.put("project_id", high);

        SaveResult specInLow = saves.save(Scenario.AUTHOR, s.create("spec", s.code() + ":SH-LOW", lowFields));
        SaveResult specInMid = saves.save(Scenario.AUTHOR, s.create("spec", s.code() + ":SH-MID", midFields));
        SaveResult specInHigh = saves.save(Scenario.AUTHOR, s.create("spec", s.code() + ":SH-HIGH", highFields));

        // Real DB move in BOTH directions (low -> high and high -> low) plus same-project edit with title change
        assertThat(saves.save(Scenario.AUTHOR, s.edit("spec", specInLow.id(), 1, Map.of("project_id", high))).version())
                .isEqualTo(2);
        assertThat(saves.save(Scenario.AUTHOR, s.edit("spec", specInLow.id(), 2, Map.of("project_id", low))).version())
                .isEqualTo(3);
        assertThat(saves.save(Scenario.AUTHOR,
                s.edit("spec", specInLow.id(), 3, Map.of("project_id", low, "title", "renamed-in-low"))).version())
                .isEqualTo(4);

        Rows realRows = s.bean(Rows.class);
        SpecId lowId = SpecId.of(specInLow.id());
        SpecId midId = SpecId.of(specInMid.id());
        SpecId highId = SpecId.of(specInHigh.id());

        // 1. Concurrent move to already-pinned target project (low -> mid): second pinSpecInProject succeeds
        Rows alreadyPinnedRetry = pinFailsOnceThenSpecReadsAs(realRows, lowId, midId);
        SaveResult movedRetry1 = s.ctx().tx(() -> saveOperationWith(s, alreadyPinnedRetry).run(Scenario.AUTHOR,
                Channel.AUTHOR, s.edit("spec", specInLow.id(), 4, Map.of("project_id", mid, "title", "retry-1"))));
        assertThat(movedRetry1.version()).isEqualTo(5);

        // Move back to low so next case starts cleanly in low
        saves.save(Scenario.AUTHOR, s.edit("spec", specInLow.id(), 5, Map.of("project_id", low)));

        // 2. Concurrent move to higher unpinned project (high > mid): pinProject(high) + pinSpecInProject succeeds
        Rows higherProjectRetry = pinFailsOnceThenSpecReadsAs(realRows, lowId, highId);
        SaveResult movedRetry2 = s.ctx().tx(() -> saveOperationWith(s, higherProjectRetry).run(Scenario.AUTHOR,
                Channel.AUTHOR, s.edit("spec", specInLow.id(), 6, Map.of("project_id", mid, "title", "retry-2"))));
        assertThat(movedRetry2.version()).isEqualTo(7);

        // Move back to low
        saves.save(Scenario.AUTHOR, s.edit("spec", specInLow.id(), 7, Map.of("project_id", low)));

        // 3. Concurrent move to higher unpinned project (high) where second pinSpecInProject ALSO fails -> CONCURRENT_MODIFICATION
        Rows higherProjectDoubleFail = pinAlwaysFailsThenSpecReadsAs(realRows, lowId, highId);
        assertThatThrownBy(() -> s.ctx().tx(() -> saveOperationWith(s, higherProjectDoubleFail).run(Scenario.AUTHOR,
                Channel.AUTHOR, s.edit("spec", specInLow.id(), 8, Map.of("project_id", mid)))))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                    assertThat(e.args()).containsExactly("spec", specInLow.id());
                });

        // 4. Concurrent move from mid -> high where spec moved to LOWER project (low < maxPinned high) -> CONCURRENT_MODIFICATION
        AtomicBoolean failedOnce4 = new AtomicBoolean();
        Rows lowerProjectFail = new DelegatingRows(realRows) {
            @Override
            public boolean pinSpecInProject(SpecId id, ProjectId project) {
                failedOnce4.set(true);
                return false;
            }

            @Override
            public Spec spec(SpecId id) {
                return failedOnce4.get() && Objects.equals(midId, id) ? super.spec(lowId) : super.spec(id);
            }
        };
        assertThatThrownBy(() -> s.ctx().tx(() -> saveOperationWith(s, lowerProjectFail).run(Scenario.AUTHOR,
                Channel.AUTHOR, s.edit("spec", specInMid.id(), 1, Map.of("project_id", high)))))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                    assertThat(e.args()).containsExactly("spec", specInMid.id());
                });
    }

    @Test
    @DisplayName("Rows resolves targets, rejects missing rows, checks versions, and translates stale saves to VERSION_CONFLICT")
    void rowsLookupVersionAndOptimisticLockingCoverage(Scenario s) {
        SaveResult issue = s.newIssue("rows-issue");
        SaveResult spec = s.newSpec("rows-spec");
        SaveResult task = s.newTask("rows-task");
        SaveResult crit = s.newCriterion("rows-1", "M1", "C1");

        Rows rows = s.bean(Rows.class);
        ProjectId project = ProjectId.of(s.projectId());
        IssueId issueId = IssueId.of(issue.id());
        SpecId specId = SpecId.of(spec.id());
        TaskId taskId = TaskId.of(task.id());
        CriterionId critId = CriterionId.of(crit.id());

        // Target resolution: found vs not found for all 4 entities
        assertThat(rows.issueTarget(issueId, Scope.ISSUE_UPDATE))
                .isEqualTo(Resolution.of(new Target(project, Scope.ISSUE_UPDATE)));
        assertThat(rows.specTarget(specId, Scope.SPEC_UPDATE))
                .isEqualTo(Resolution.of(new Target(project, Scope.SPEC_UPDATE)));
        assertThat(rows.taskTarget(taskId, Scope.TASK_UPDATE))
                .isEqualTo(Resolution.of(new Target(project, Scope.TASK_UPDATE)));
        assertThat(rows.criterionTarget(critId, Scope.CRITERION_UPDATE))
                .isEqualTo(Resolution.of(new Target(project, Scope.CRITERION_UPDATE)));

        assertThat(rows.issueTarget(IssueId.of(s.issueId(99)), Scope.ISSUE_UPDATE))
                .isInstanceOf(Resolution.Unresolved.class);
        assertThat(rows.specTarget(SpecId.of(s.specId(99)), Scope.SPEC_UPDATE))
                .isInstanceOf(Resolution.Unresolved.class);
        assertThat(rows.taskTarget(TaskId.of(s.taskId(99)), Scope.TASK_UPDATE))
                .isInstanceOf(Resolution.Unresolved.class);
        assertThat(rows.criterionTarget(CriterionId.of(s.criterionId("99")), Scope.CRITERION_UPDATE))
                .isInstanceOf(Resolution.Unresolved.class);

        // Not-found lookups on *ForWrite and direct loaders
        Expect.fails(() -> rows.project(ProjectId.of("no-such-proj")), LookupCode.NOT_FOUND);
        Expect.fails(() -> rows.issueForWrite(IssueId.of(s.issueId(99)), 1L), LookupCode.NOT_FOUND);
        Expect.fails(() -> rows.specForWrite(SpecId.of(s.specId(99)), 1L), LookupCode.NOT_FOUND);
        Expect.fails(() -> rows.taskForWrite(TaskId.of(s.taskId(99)), 1L), LookupCode.NOT_FOUND);
        Expect.fails(() -> rows.criterionForWrite(CriterionId.of(s.criterionId("99")), 1L), LookupCode.NOT_FOUND);

        // Version checks on *ForWrite (null expected passes, stale expected fails VERSION_CONFLICT)
        assertThat(rows.specForWrite(specId, null).version()).isEqualTo(1L);
        assertThat(rows.taskForWrite(taskId, null).version()).isEqualTo(1L);
        assertThat(rows.criterionForWrite(critId, null).version()).isEqualTo(1L);
        Expect.fails(() -> rows.specForWrite(specId, 9L), ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> rows.taskForWrite(taskId, 9L), ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> rows.criterionForWrite(critId, 9L), ConflictCode.VERSION_CONFLICT);

        // Stale saveSpec, saveTask, saveCriterion translate OptimisticLockingFailureException to VERSION_CONFLICT
        Spec staleSpec = s.spec(spec.id());
        Task staleTask = s.task(task.id());
        Criterion staleCrit = s.criterion(crit.id());

        SaveService saves = s.bean(SaveService.class);
        saves.save(Scenario.AUTHOR, s.edit("spec", spec.id(), 1, Map.of("title", "bumped-spec")));
        saves.save(Scenario.AUTHOR, s.edit("task", task.id(), 1, Map.of("title", "bumped-task")));
        saves.save(Scenario.AUTHOR, s.edit("criterion", crit.id(), 1, Map.of("criterion_text", "bumped-crit")));

        Instant later = Instant.parse("2026-11-16T00:00:00Z");
        LedgerException specConflict = Expect.failure(() -> s.ctx().tx(() -> ScopedValue
                .where(ActorScope.CURRENT, AuthorId.OWNER)
                .call(() -> rows.saveSpec(staleSpec.transitioned(org.veridger.domain.rule.SpecStatus.ACTIVE, later)))),
                ConflictCode.VERSION_CONFLICT);
        assertThat(specConflict.args()).containsExactly("spec", spec.id(), "1", "2");

        LedgerException taskConflict = Expect.failure(() -> s.ctx().tx(() -> ScopedValue
                .where(ActorScope.CURRENT, AuthorId.OWNER)
                .call(() -> rows.saveTask(staleTask.transitioned(org.veridger.domain.rule.TaskState.ACTIVE, later)))),
                ConflictCode.VERSION_CONFLICT);
        assertThat(taskConflict.args()).containsExactly("task", task.id(), "1", "2");

        LedgerException critConflict = Expect.failure(() -> s.ctx().tx(() -> ScopedValue
                .where(ActorScope.CURRENT, AuthorId.OWNER)
                .call(() -> rows.saveCriterion(staleCrit.transitioned(org.veridger.domain.rule.CriterionState.ACTIVE)))),
                ConflictCode.VERSION_CONFLICT);
        assertThat(critConflict.args()).containsExactly("criterion", crit.id(), "1", "2");
    }
}
