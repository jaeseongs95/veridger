// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.testing.TestOwners;

/**
 * The whole test scope of a task is moved to another milestone of the task in one operation, and what it does not have there
 * stays in sight.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestScopeMoveTest {

    private static final String OLD = "18.2.0";
    private static final String TARGET = "18.3.0";
    private static final String LATER = "18.4.0";

    private static void milestones(Scenario s) {
        for (String milestone : List.of(OLD, TARGET, LATER)) {
            s.ensureMilestone(milestone);
        }
        TestRuns.enable(s, OLD);
    }

    private static String milestoneId(Scenario s, String name) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), name).orElseThrow().id();
    }

    /** A task that is an item of each of the milestones. */
    private static String task(Scenario s, String... milestones) {
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("work that moves")), Scenario.REASON, milestones[0])).id();
        for (int i = 1; i < milestones.length; i++) {
            item(s, task, milestones[i], true);
        }
        return task;
    }

    private static void item(Scenario s, String task, String milestone, boolean linked) {
        s.bean(MilestoneService.class).changeItemLink(s.projectId(), milestoneId(s, milestone), HistoryEntity.TASK, task,
                linked);
    }

    private static BatchOpInput.TestLink add(Scenario s, String task, String milestone, String mode, String kind, String pattern) {
        return new BatchOpInput.TestLink(s.projectId(), "task", task, "add", null, milestone, mode, kind, pattern, null, null,
                Scenario.REASON);
    }

    private static BatchOpInput.TestLink move(Scenario s, String entity, String id, String milestone) {
        return new BatchOpInput.TestLink(s.projectId(), entity, id, "move", null, milestone, null, null, null, null, null,
                Scenario.REASON);
    }

    private static List<WriteResult> write(Scenario s, BatchOpInput... operations) {
        return new ArrayList<>(s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(operations)).results());
    }

    private static WriteResult.TestLinkResult moved(Scenario s, String task, String milestone) {
        return (WriteResult.TestLinkResult) write(s, move(s, "task", task, milestone)).getFirst();
    }

    private static Set<String> members(Scenario s, String task) {
        return s.bean(TestScopeRepository.class).members(new Owner("TASK", task));
    }

    private static List<String> linkedMilestones(Scenario s, String task) {
        return s.bean(TestScopeRepository.class).links(s.projectId(), new Owner("TASK", task)).stream()
                .map(TestScopeRepository.Link::milestoneId).distinct().toList();
    }

    private static List<String> milestonesOfRow(Scenario s, long historyId) {
        return s.ctx().jdbc().sql("SELECT milestone_name FROM history_milestone WHERE history_id = :id ORDER BY milestone_name")
                .param("id", historyId).query(String.class).list();
    }

    private static void retire(Scenario s, String caseId) {
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), caseId,
                0L, null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null,
                Scenario.REASON));
    }

    private static void finish(Scenario s, String task) {
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("task", task, s.task(task).version(), "COMPLETED", Scenario.EVIDENCE)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10683")
    @Test
    @DisplayName("a scope that reads a milestone the task has left is moved to another of its milestones in one operation: the "
            + "cases that the target does not have and the retired ones are listed and kept as dropped, a case that only the "
            + "target has is added after it, and the task can then be completed")
    void aScopeThatWasLeftBehindIsMoved(Scenario s) {
        milestones(s);
        TestRuns.attribute(s, "test_gate", "Y");
        String stays = TestRuns.newCase(s, "m::stays", OLD, TARGET, LATER).id();
        String onlyOld = TestRuns.newCase(s, "m::only_old", OLD).id();
        String gone = TestRuns.newCase(s, "m::retired", OLD, TARGET).id();
        String task = task(s, OLD, TARGET, LATER);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", onlyOld),
                add(s, task, OLD, "INCLUDE", "CASE", gone));
        retire(s, gone);
        item(s, task, OLD, false);
        Expect.fails(() -> finish(s, task), TransitionCode.TESTS_INCOMPLETE);

        WriteResult.TestLinkResult result = moved(s, task, TARGET);

        assertThat(result.fromMilestoneId()).isEqualTo(milestoneId(s, OLD));
        assertThat(result.milestoneId()).isEqualTo(milestoneId(s, TARGET));
        assertThat(result.linkNo()).isNull();
        assertThat(result.links()).isEqualTo(3);
        assertThat(result.members()).isEqualTo(1);
        assertThat(result.left()).isEqualTo(1);
        assertThat(result.dropped()).containsExactly(onlyOld);
        assertThat(result.retired()).containsExactly(gone);
        assertThat(members(s, task)).containsExactly(stays);
        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, TARGET));
        assertThat(TestRuns.dropped(s, "TASK", task)).contains(onlyOld, gone);
        assertThat(milestonesOfRow(s, result.historyId())).containsExactly(OLD, TARGET);

        String added = TestRuns.newCase(s, "m::only_target", TARGET).id();
        write(s, add(s, task, TARGET, "INCLUDE", "CASE", added));
        TestRuns.publish(s, TARGET, "PASS", "m::stays", "m::only_target");
        finish(s, task);
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(TestRuns.dropped(s, "TASK", task)).contains(onlyOld).doesNotContain(added, stays);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10684")
    @Test
    @DisplayName("the rules of a moved scope count the cases of the target, a case that was met and is not there is dropped too, and "
            + "one that a rule excludes is not")
    void theRulesCountTheCasesOfTheTarget(Scenario s) {
        milestones(s);
        String met = TestRuns.newCase(s, "r::met", OLD).id();
        String excluded = TestRuns.newCase(s, "r::excluded", OLD, TARGET).id();
        String newThere = TestRuns.newCase(s, "r::new", TARGET).id();
        String tag = TestRuns.tag(s, "moving");
        for (String id : List.of(met, excluded, newThere)) {
            s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), id,
                    0L, null, null, null, null, null, null, null, null, null, null, null, List.of(tag), null, null, null,
                    Scenario.REASON));
        }
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "TAG", tag), add(s, task, OLD, "EXCLUDE", "CASE", excluded));
        TestRuns.publish(s, OLD, "PASS", "r::met");
        assertThat(members(s, task)).containsExactly(met);
        // the exclusion had taken its case out before it was met: that one is owed already
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(excluded);

        WriteResult.TestLinkResult result = moved(s, task, TARGET);

        assertThat(members(s, task)).containsExactly(newThere);
        assertThat(result.dropped()).containsExactly(met);
        assertThat(result.retired()).isEmpty();
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactlyInAnyOrder(met, excluded);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10685")
    @Test
    @DisplayName("a move that names no other active milestone of the record, or a link, or comes from a session without the grant, "
            + "is refused and changes nothing, also inside a batch")
    void aRefusedMoveChangesNothing(Scenario s) {
        milestones(s);
        String stays = TestRuns.newCase(s, "x::stays", OLD, TARGET).id();
        String task = task(s, OLD, TARGET);
        String without = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays));
        String spec = s.newSpec("no scope of its own").id();

        Expect.fails(() -> write(s, move(s, "task", task, OLD)), TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> write(s, move(s, "task", without, TARGET)), LookupCode.NOT_FOUND);
        refusedFor(() -> write(s, move(s, "task", task, LATER)), "milestone_id", ValidationReason.TEST_SCOPE_MILESTONE);
        refusedFor(() -> write(s, move(s, "spec", spec, TARGET)), "action", ValidationReason.EXISTS_ONLY_FOR);
        refusedFor(() -> write(s, move(s, "task", task, "")), "milestone_id", ValidationReason.REQUIRED);
        refusedFor(() -> write(s, new BatchOpInput.TestLink(s.projectId(), "task", task, "move", null, TARGET, null, null, null,
                null, 1, Scenario.REASON)), "link_no", ValidationReason.EXISTS_ONLY_FOR);
        Expect.fails(() -> s.bean(BatchService.class).batch(s.actorWith("task_update"), Scenario.uuid(),
                List.of(move(s, "task", task, TARGET))), TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> write(s, move(s, "task", task, TARGET), move(s, "task", without, TARGET)), LookupCode.NOT_FOUND);

        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, OLD));
        assertThat(members(s, task)).containsExactly(stays);
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10686")
    @Test
    @DisplayName("a scope is not moved into a closed milestone, nor out of a closed one that still has the record")
    void aClosedMilestoneKeepsItsScopes(Scenario s) {
        milestones(s);
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", TestRuns.newCase(s, "c::one", OLD).id()));
        TestRuns.publish(s, OLD, "PASS", "c::one");
        finish(s, task);
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("task", task, s.task(task).version(), "VERIFIED", Scenario.EVIDENCE)));

        close(s, TARGET);
        Expect.fails(() -> write(s, move(s, "task", task, TARGET)), TransitionCode.MILESTONE_NOT_ACTIVE);
        s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(milestoneId(s, TARGET)),
                MilestoneStatus.ACTIVE, TestOwners.OWNER);
        close(s, OLD);
        Expect.fails(() -> write(s, move(s, "task", task, TARGET)), TransitionCode.MILESTONE_NOT_ACTIVE);
        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, OLD));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWRB02")
    @Test
    @DisplayName("a case that a scope gets back by moving again leaves the taken-out list of the milestone that did not have it")
    void aCaseThatComesBackLeavesTheList(Scenario s) {
        milestones(s);
        String stays = TestRuns.newCase(s, "r::stays", OLD, TARGET).id();
        String onlyOld = TestRuns.newCase(s, "r::only_old", OLD).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", onlyOld));
        moved(s, task, TARGET);
        TestScopeDropRepository drops = s.bean(TestScopeDropRepository.class);
        assertThat(drops.countOfMilestone(milestoneId(s, TARGET))).isEqualTo(1);

        moved(s, task, OLD);

        assertThat(members(s, task)).containsExactlyInAnyOrder(stays, onlyOld);
        assertThat(drops.countOfMilestone(milestoneId(s, TARGET))).isZero();
    }

    private static void close(Scenario s, String milestone) {
        s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(milestoneId(s, milestone)),
                MilestoneStatus.CLOSED, TestOwners.OWNER);
    }

    private static void refusedFor(Runnable write, String path, ValidationReason reason) {
        ValidationException refused = (ValidationException) Expect.failure(write::run, ValidationCode.VALIDATION_FAILED);
        assertThat(refused.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.path()).endsWith(path);
            assertThat(issue.reason()).isEqualTo(reason);
        });
    }
}
