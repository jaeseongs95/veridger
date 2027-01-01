// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.veridger.testing.Refusals.failedWith;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.LockWaits;

/**
 * The writes that a milestone guards meet the change of that milestone, or of the project of their record, in two transactions on
 * two connections. Each race is made deterministic by the lock of the database and not by the clock: the first transaction does
 * its work and stays open ({@link HeldTransaction}); the second is started and the test waits until the database shows it waiting
 * for the first, or until it has ended without waiting; then the first commits. A save that pins the project of its record first
 * (Tier 1) waits for the first transaction and then sees what it committed. A save that does not pin it reads the state before the
 * first transaction committed, and the outcome that the assertions refuse is stored.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneLockRaceTest {

    private static final String MILESTONE = "M-RACE";

    // ---- MILESTONE_NOT_ACTIVE against a close of the milestone (the close holds the Tier-1 pin of the project) ----

    // ---- the save paths that create a record in a milestone, against a close of that milestone ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8366")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"issue", "spec", "task"})
    @DisplayName("a create that names a milestone and meets the close of that milestone waits for it and is refused with MILESTONE_NOT_ACTIVE; the closed milestone gets no record")
    void createInAMilestoneWaitsForItsClose(String entity, Scenario s) throws Exception {
        s.ensureMilestone(MILESTONE);
        String title = "race-create-" + entity;
        Map<String, Map<String, String>> fieldsOf = Map.of("issue", s.issueFields(title), "spec", s.specFields(title), "task",
                s.taskFields(title));
        Map<String, String> fields = fieldsOf.get(entity);
        SaveService saves = s.bean(SaveService.class);

        Optional<ErrorCode> outcome = whileClosing(s, () -> saves.save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(),
                entity, null, 0L, Fields.of(fields), Scenario.REASON, MILESTONE)));

        assertThat(outcome).contains(TransitionCode.MILESTONE_NOT_ACTIVE);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM milestone_item WHERE milestone_id = ?")
                .param(milestoneId(s)).query(Long.class).single())
                .as("a record was added to a closed milestone").isZero();
        assertThat(storedWithTitle(s, title)).as("the refused create stored its record").isZero();
    }

    // ---- a batch edit of a specification that moves between two other projects ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9880")
    @Test
    @DisplayName("a batch that edits a specification while it moves between two projects answers a session without a grant there as for an id that no record has, and a session with the grants with CONCURRENT_MODIFICATION")
    void batchEditOfAMovingSpecTellsAStrangerNothing(Scenario s) throws Exception {
        String from = s.otherProject();
        String to = s.otherProject();
        s.grant(Scenario.AUTHOR, from, "spec");
        s.grant(Scenario.AUTHOR, to, "spec");
        String stranger = s.actorWith("spec");
        SaveService saves = s.bean(SaveService.class);
        Map<String, String> fields = s.specFields("moving");
        fields.put("project_id", from);
        String spec = saves.save(Scenario.AUTHOR, s.create("spec", s.code() + ":MOVING", fields)).id();

        Throwable hidden = whileMovingSpec(s, spec, 1L, to, stranger);
        Throwable known = whileMovingSpec(s, spec, 2L, from, Scenario.AUTHOR);

        assertThat(hidden).satisfies(failedWith(LookupCode.NOT_FOUND, "spec", spec));
        assertThat(known).satisfies(failedWith(ConflictCode.CONCURRENT_MODIFICATION, "spec", spec));
    }

    // ---- a move of a task to another project against a milestone link in the project it leaves ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8371")
    @Test
    @DisplayName("a task move that meets a milestone link of the task waits for it and leaves no link in the project it left")
    void taskMoveWaitsForAMilestoneLinkOfTheTask(Scenario s) throws Exception {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "task");
        String milestoneId = milestone(s);
        SaveResult task = freeTask(s, "MLK-TASK-1");
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);

        HeldTransaction<Boolean> link = HeldTransaction.start(s.ctx(), () -> {
            milestones.changeItemLink(s.projectId(), milestoneId, HistoryEntity.TASK, task.id(), true);
            return true;
        });
        Optional<ErrorCode> moved = link.commitAgainst(() -> saves.save(Scenario.AUTHOR,
                s.edit("task", task.id(), 1L, Map.of("project_id", target))));

        assertThat(moved).as("the move").isEmpty();
        assertThat(s.task(task.id()).projectId().value()).isEqualTo(target);
        assertThat(linksOutside(s, task.id(), target)).as("a milestone link of the project the task left").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8372")
    @Test
    @DisplayName("a milestone link that meets a move of its task waits for it and is refused, so no link is left in the project the task left")
    void milestoneLinkWaitsForAMoveOfItsTask(Scenario s) throws Exception {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "task");
        String milestoneId = milestone(s);
        SaveResult task = freeTask(s, "MLK-TASK-2");
        MilestoneService milestones = s.bean(MilestoneService.class);

        Optional<ErrorCode> linked = whileMovingTask(s, task.id(), target,
                () -> milestones.changeItemLink(s.projectId(), milestoneId, HistoryEntity.TASK, task.id(), true));

        assertThat(linked).contains(LookupCode.NOT_FOUND);
        assertThat(linksOutside(s, task.id(), target)).as("a milestone link of the project the task left").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8373")
    @Test
    @DisplayName("a milestone link by name that read its task before a move of the task committed is refused with CONCURRENT_MODIFICATION")
    void milestoneLinkByNameRechecksTheProjectOfItsTask(Scenario s) throws Exception {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "task");
        milestone(s);
        SaveResult task = freeTask(s, "MLK-TASK-3");
        MilestoneService milestones = s.bean(MilestoneService.class);

        Optional<ErrorCode> linked = whileMovingTask(s, task.id(), target,
                () -> milestones.changeItemMilestone(HistoryEntity.TASK, task.id(), MILESTONE, true));

        assertThat(linked).contains(ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(linksOutside(s, task.id(), target)).as("a milestone link of the project the task left").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8374")
    @Test
    @DisplayName("a batch task move that meets a milestone link of the task waits for it and leaves no link in the project it left")
    void batchTaskMoveWaitsForAMilestoneLinkOfTheTask(Scenario s) throws Exception {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "task");
        String milestoneId = milestone(s);
        SaveResult task = freeTask(s, "MLK-TASK-4");
        MilestoneService milestones = s.bean(MilestoneService.class);
        BatchService batch = s.bean(BatchService.class);

        HeldTransaction<Boolean> link = HeldTransaction.start(s.ctx(), () -> {
            milestones.changeItemLink(s.projectId(), milestoneId, HistoryEntity.TASK, task.id(), true);
            return true;
        });
        Optional<ErrorCode> moved = link.commitAgainst(() -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                BatchOpInput.Save.of("task", Fields.of("project_id", target), Scenario.REASON, task.id(), 1L))));

        assertThat(moved).as("the move").isEmpty();
        assertThat(s.task(task.id()).projectId().value()).isEqualTo(target);
        assertThat(linksOutside(s, task.id(), target)).as("a milestone link of the project the task left").isZero();
    }

    // ---- the two transactions ----

    /** The number of issues, specs and tasks of this title in the project. */
    private static long storedWithTitle(Scenario s, String title) {
        return s.ctx().jdbc().sql("""
                SELECT (SELECT COUNT(*) FROM issue WHERE project_id = :project AND title = :title)
                     + (SELECT COUNT(*) FROM spec WHERE project_id = :project AND title = :title)
                     + (SELECT COUNT(*) FROM task WHERE project_id = :project AND title = :title)
                """).param("project", s.projectId()).param("title", title).query(Long.class).single();
    }

    /** Closes the milestone in a transaction that stays open, runs {@code write} against it, and lets the close commit. */
    private static Optional<ErrorCode> whileClosing(Scenario s, ThrowingCallable write) throws Exception {
        String milestoneId = milestoneId(s);
        MilestoneService milestones = s.bean(MilestoneService.class);
        HeldTransaction<Boolean> close = HeldTransaction.start(s.ctx(), () -> milestones.changeStatus(s.projectId(),
                s.readMilestone(milestoneId), MilestoneStatus.CLOSED, TestOwners.OWNER));
        Optional<ErrorCode> outcome = close.commitAgainst(write);
        assertThat(milestones.list(s.projectId(), true)).filteredOn(m -> MILESTONE.equals(m.name()))
                .extracting(MilestoneService.Milestone::status).containsExactly(MilestoneStatus.CLOSED);
        return outcome;
    }

    /**
     * Moves the specification to {@code target} in a transaction that stays open, starts a batch of {@code editor} that would
     * bring it into the project of the scenario, and lets the move commit.
     *
     * @return what the batch failed with
     */
    private static Throwable whileMovingSpec(Scenario s, String spec, long version, String target, String editor)
            throws Exception {
        SaveService saves = s.bean(SaveService.class);
        BatchService batch = s.bean(BatchService.class);
        HeldTransaction<SaveResult> move = HeldTransaction.start(s.ctx(), () -> saves.save(Scenario.AUTHOR,
                s.edit("spec", spec, version, Map.of("project_id", target))));
        return move.commitBefore(() -> catchThrowable(() -> batch.batch(editor, Scenario.uuid(), List.of(
                BatchOpInput.Save.of("spec", Fields.of("project_id", s.projectId()), Scenario.REASON, spec,
                        version + 1)))));
    }

    /** Moves the task to {@code target} in a transaction that stays open, runs {@code write}, and lets the move commit. */
    private static Optional<ErrorCode> whileMovingTask(Scenario s, String task, String target, ThrowingCallable write)
            throws Exception {
        SaveService saves = s.bean(SaveService.class);
        HeldTransaction<SaveResult> move = HeldTransaction.start(s.ctx(), () -> saves.save(Scenario.AUTHOR,
                s.edit("task", task, 1L, Map.of("project_id", target))));
        Optional<ErrorCode> outcome = move.commitAgainst(write);
        assertThat(s.task(task).projectId().value()).isEqualTo(target);
        return outcome;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10491")
    @Test
    @DisplayName("a batch that completes records of two milestones pins them in one order before its first operation, so that a "
            + "writer that takes them in that order cannot deadlock with it")
    void aBatchOfCompletionsPinsItsMilestonesInOneOrder(Scenario s) throws Exception {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        String other = "18.1.0";
        s.ensureMilestone(other);
        List<String> ids = Stream.of(MILESTONE, other).map(name -> s.bean(MilestoneRepository.class)
                .find(s.projectId(), name).orElseThrow()).sorted(Comparator.comparing(MilestoneRepository.Stored::id))
                .map(MilestoneRepository.Stored::name).toList();
        String inFirst = specIn(s, ids.getFirst());
        String inSecond = specIn(s, ids.getLast());
        String firstId = s.bean(MilestoneRepository.class).find(s.projectId(), ids.getFirst()).orElseThrow().id();
        String secondId = s.bean(MilestoneRepository.class).find(s.projectId(), ids.getLast()).orElseThrow().id();
        assertRunsBesideAWriterOfBoth(s, firstId, secondId,
                List.of(completionOf(s, inSecond), completionOf(s, inFirst)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10652")
    @Test
    @DisplayName("a batch that completes a record of the later milestone, creates a specification in the earlier one and "
            + "completes it pins both in one order before its first operation, so that a writer that takes them in that order "
            + "cannot deadlock with it")
    void aBatchThatCompletesARecordItCreatesPinsItsMilestoneFirst(Scenario s) throws Exception {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        String other = "18.1.0";
        s.ensureMilestone(other);
        List<MilestoneRepository.Stored> ordered = Stream.of(MILESTONE, other).map(name -> s.bean(MilestoneRepository.class)
                .find(s.projectId(), name).orElseThrow()).sorted(Comparator.comparing(MilestoneRepository.Stored::id)).toList();
        String inSecond = specIn(s, ordered.getLast().name());
        String created = s.code() + ":CREATED";

        assertRunsBesideAWriterOfBoth(s, ordered.getFirst().id(), ordered.getLast().id(), List.of(
                completionOf(s, inSecond),
                new BatchOpInput.Save("spec", Fields.of(s.specFields("made and done")), Scenario.REASON, created, 0L,
                        ordered.getFirst().name(), null),
                new BatchOpInput.Transition("spec", created, 1L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                        s.archivedAttachment(Scenario.AUTHOR), "A document; no test can check it.")));
    }

    /**
     * Runs a batch of {@code ops} against a writer that holds the summary of the first milestone and takes that of the second
     * once the batch waits for it: both end without a deadlock.
     */
    private static void assertRunsBesideAWriterOfBoth(Scenario s, String firstId, String secondId, List<BatchOpInput> ops)
            throws Exception {
        TestMilestonePin pin = s.bean(TestMilestonePin.class);
        CompletableFuture<Integer> holding = new CompletableFuture<>();
        CountDownLatch blocked = new CountDownLatch(1);

        Future<Boolean> holder = Parallel.start(() -> s.bean(TransactionTemplate.class).execute(_ -> {
            pin.pin(s.projectId(), firstId);
            holding.complete(LockWaits.backendPid(s.ctx().jdbc()));
            try {
                if (!blocked.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the batch never waited");
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(stopped);
            }
            pin.pin(s.projectId(), secondId);
            return true;
        }));
        int holderPid = holding.get(60, TimeUnit.SECONDS);
        Future<?> batch = Parallel.start(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), ops));
        try {
            LockWaits.awaitWaitingFor(s.ctx().jdbc(), holderPid);
        } finally {
            blocked.countDown();
        }

        assertThat(holder.get(60, TimeUnit.SECONDS)).isTrue();
        assertThatCode(() -> batch.get(60, TimeUnit.SECONDS)).as("the batch").doesNotThrowAnyException();
    }

    private static String specIn(Scenario s, String milestone) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "spec", null, 0L,
                Fields.of(s.specFields("done in " + milestone)), Scenario.REASON, milestone)).id();
    }

    private static BatchOpInput completionOf(Scenario s, String spec) {
        return new BatchOpInput.Transition("spec", spec, s.spec(spec).version(), "COMPLETED", Scenario.REASON,
                Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), "A document; no test can check it.");
    }

    // ---- fixtures and reads ----

    private static String milestone(Scenario s) {
        s.ensureMilestone(MILESTONE);
        return milestoneId(s);
    }

    private static String milestoneId(Scenario s) {
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream().filter(m -> MILESTONE.equals(m.name()))
                .findFirst().orElseThrow().id();
    }

    /** A task with a free-form id, which may move to another project. */
    private static SaveResult freeTask(Scenario s, String name) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", s.code() + ":" + name, s.taskFields(name)));
    }

    /** The milestone links of the task that are kept in a project other than the one the task is in. */
    private static long linksOutside(Scenario s, String task, String project) {
        return s.ctx().jdbc().sql(
                "SELECT COUNT(*) FROM milestone_item WHERE item_kind = 'task' AND item_id = ? AND project_id <> ?")
                .param(task).param(project).query(Long.class).single();
    }
}
