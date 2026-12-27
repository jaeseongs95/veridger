// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.value.ProjectId;

/**
 * Two batches that lock the test summaries of the same two milestones, with their operations in opposite orders. A third
 * transaction holds the summary that comes first; the test waits until the database shows the first batch waiting for it and
 * the second waiting behind the first, and then lets it go. A batch that locked the summaries in the order of its operations
 * would hold the other summary by then, and the two would wait for each other: the database would abort one of them.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneSummaryLockOrderTest {

    /** Two milestones in the order of their ids, which is the order of their summaries. */
    private record Milestones(MilestoneRepository.Stored low, MilestoneRepository.Stored high) {

        static Milestones of(Scenario s) {
            TestRuns.enable(s, "one");
            s.ensureMilestone("two");
            TestRuns.attribute(s, "test_gate", "Y");
            MilestoneRepository rows = s.bean(MilestoneRepository.class);
            List<MilestoneRepository.Stored> sorted = Stream.of("one", "two")
                    .map(name -> rows.find(s.projectId(), name).orElseThrow())
                    .sorted(Comparator.comparing(MilestoneRepository.Stored::id)).toList();
            TestRuns.newCase(s, "x::low", sorted.getFirst().name());
            TestRuns.newCase(s, "x::high", sorted.getLast().name());
            TestRuns.publish(s, sorted.getFirst().name(), "PASS", "x::low");
            TestRuns.publish(s, sorted.getLast().name(), "PASS", "x::high");
            return new Milestones(sorted.getFirst(), sorted.getLast());
        }
    }

    /** A task in the milestone. */
    private static String task(Scenario s, MilestoneRepository.Stored milestone) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("work of " + milestone.name())), Scenario.REASON, milestone.name())).id();
    }

    /** A task in the milestone whose scope holds the met case of the milestone. */
    private static String scopedTask(Scenario s, MilestoneRepository.Stored milestone) {
        String task = task(s, milestone);
        batch(s, Scenario.AUTHOR, List.of(selector(s, task)));
        return task;
    }

    /** Adds a selector without naming the milestone, which the batch reads from the task. */
    private static BatchOpInput selector(Scenario s, String task) {
        return TestRuns.rule(s, "task", task, null, "TAG", "x");
    }

    private static BatchOpInput completion(Scenario s, String actor, String task) {
        return new BatchOpInput.Transition("task", task, s.task(task).version(), "COMPLETED", Scenario.REASON,
                Scenario.EVIDENCE, null, null, s.archivedAttachment(actor));
    }

    private static BatchResult batch(Scenario s, String actor, List<BatchOpInput> ops) {
        return s.bean(BatchService.class).batch(actor, Scenario.uuid(), ops);
    }

    /** Holds the first summary, queues a batch of the author and then one of {@code other} for it, and lets it go. */
    private static HeldTransaction.Met<BatchResult, BatchResult> meet(Scenario s, Milestones of,
            List<BatchOpInput> ofAuthor, String other, List<BatchOpInput> ofOther) throws Exception {
        HeldTransaction<String> held = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT milestone_id FROM test_ms_summary WHERE project_id = :project AND milestone_id = :milestone FOR UPDATE")
                .param("project", s.projectId()).param("milestone", of.low().id()).query(String.class).single());
        return held.commitBeforeBoth(() -> batch(s, Scenario.AUTHOR, ofAuthor), () -> batch(s, other, ofOther));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9881")
    @Test
    @DisplayName("two batches that complete tasks of the same two milestones in opposite orders wait for each other's summaries in one order, and both commit")
    void twoBatchesOfCompletionsDoNotDeadlock(Scenario s) throws Exception {
        Milestones of = Milestones.of(s);
        String second = s.actorWith("task");
        List<String> ascending = List.of(scopedTask(s, of.low()), scopedTask(s, of.high()));
        List<String> descending = List.of(scopedTask(s, of.high()), scopedTask(s, of.low()));

        var met = meet(s, of, ascending.stream().map(task -> completion(s, Scenario.AUTHOR, task)).toList(),
                second, descending.stream().map(task -> completion(s, second, task)).toList());

        assertThat(met.first().results()).hasSize(2);
        assertThat(met.second().results()).hasSize(2);
        assertThat(Stream.concat(ascending.stream(), descending.stream())).allSatisfy(
                task -> assertThat(s.task(task).state().name()).isEqualTo("COMPLETED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9882")
    @Test
    @DisplayName("a batch that scopes tasks without naming their milestones, in the opposite order of a batch that completes tasks of these milestones, waits for the summaries in the same order, and both commit")
    void scopesWithoutAMilestoneAndCompletionsDoNotDeadlock(Scenario s) throws Exception {
        Milestones of = Milestones.of(s);
        String second = s.actorWith("test_scope");
        List<String> completed = List.of(scopedTask(s, of.low()), scopedTask(s, of.high()));
        List<String> scoped = List.of(task(s, of.high()), task(s, of.low()));

        var met = meet(s, of, completed.stream().map(task -> completion(s, Scenario.AUTHOR, task)).toList(),
                second, scoped.stream().map(task -> selector(s, task)).toList());

        assertThat(met.first().results()).hasSize(2);
        assertThat(met.second().results()).hasSize(2);
        assertThat(completed).allSatisfy(task -> assertThat(s.task(task).state().name()).isEqualTo("COMPLETED"));
        TestScopeRepository scopes = s.bean(TestScopeRepository.class);
        assertThat(scoped).allSatisfy(task -> assertThat(scopes.members(new TestScopeRepository.Owner("TASK", task))).hasSize(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d12-5")
    @Test
    @DisplayName("two batches that make cases in milestones of two projects, in opposite orders, take the projects in one order and both commit")
    void casesOfTwoProjectsInOppositeOrdersDoNotDeadlock(Scenario s) throws Exception {
        TestRuns.enable(s, "one");
        String other = s.otherProject();
        TestRuns.attributeOf(s, other, "test_cases", "Y");
        s.bean(MilestoneService.class).add(other, "one", null);
        s.grant(Scenario.AUTHOR, other, "test_sync");
        String second = s.actorWith("test_sync");
        s.grant(second, other, "test_sync");
        List<String> ascending = Stream.of(s.projectId(), other).map(ProjectId::of).sorted(LockOrder.PROJECT)
                .map(ProjectId::value).toList();

        HeldTransaction<String> held = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM project WHERE id = :id FOR UPDATE").param("id", ascending.getFirst())
                .query(String.class).single());
        var met = held.commitBeforeBoth(
                () -> batch(s, Scenario.AUTHOR, List.of(newCase(ascending.getFirst(), "a"), newCase(ascending.getLast(), "b"))),
                () -> batch(s, second, List.of(newCase(ascending.getLast(), "c"), newCase(ascending.getFirst(), "d"))));

        assertThat(met.first().results()).hasSize(2);
        assertThat(met.second().results()).hasSize(2);
    }

    /** A new unit case of the project, in its milestone "one". */
    private static BatchOpInput newCase(String project, String title) {
        return new BatchOpInput.TestCaseSave(project, null, null, "UNIT", title, null, "Verify " + title, null, null, null, null,
                null, null, null, null, null, null, List.of("one"), Scenario.REASON);
    }
}
