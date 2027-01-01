// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestService;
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
import org.veridger.domain.error.ErrorCode;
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
import org.veridger.testing.database.LockWaits;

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
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task", null, 0L,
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10733")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10753")
    @Test
    @DisplayName("two sessions that move one scope at the same time go one after the other: the second waits, moves it on from "
            + "the first target, and every case is in the scope or in its taken-out list")
    void movesToTwoMilestonesGoInTurn(Scenario s) throws Exception {
        milestones(s);
        String stays = TestRuns.newCase(s, "t::stays", OLD, TARGET, LATER).id();
        String notLater = TestRuns.newCase(s, "t::not_later", OLD, TARGET).id();
        String onlyOld = TestRuns.newCase(s, "t::only_old", OLD).id();
        String task = task(s, OLD, TARGET, LATER);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", notLater),
                add(s, task, OLD, "INCLUDE", "CASE", onlyOld));
        String other = s.actorWith("test_scope");

        held(s, move(s, "task", task, TARGET)).commitBefore(() -> s.bean(BatchService.class).batch(other, Scenario.uuid(),
                List.of(move(s, "task", task, LATER))));

        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, LATER));
        assertThat(members(s, task)).containsExactly(stays);
        assertThat(TestRuns.dropped(s, "TASK", task)).contains(notLater, onlyOld).doesNotContain(stays);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10754")
    @Test
    @DisplayName("of two sessions that move one scope to the same milestone at the same time only the first moves it; the second "
            + "waits and is refused because nothing changes")
    void onlyOneOfTwoEqualMovesHappens(Scenario s) throws Exception {
        milestones(s);
        String stays = TestRuns.newCase(s, "s::stays", OLD, TARGET).id();
        String onlyOld = TestRuns.newCase(s, "s::only_old", OLD).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", onlyOld));
        String other = s.actorWith("test_scope");

        Optional<ErrorCode> second = held(s, move(s, "task", task, TARGET))
                .commitAgainst(() -> s.bean(BatchService.class).batch(other, Scenario.uuid(),
                        List.of(move(s, "task", task, TARGET))));

        assertThat(second).contains(TransitionCode.NOTHING_CHANGES);
        assertThat(members(s, task)).containsExactly(stays);
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(onlyOld);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10755")
    @Test
    @DisplayName("a move that meets a link being added to the scope waits for it, carries the new link to the target and lists its "
            + "case that the target does not have")
    void aMoveCarriesALinkAddedMeanwhile(Scenario s) throws Exception {
        milestones(s);
        String stays = TestRuns.newCase(s, "a::stays", OLD, TARGET).id();
        String added = TestRuns.newCase(s, "a::added", OLD).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays));

        held(s, add(s, task, OLD, "INCLUDE", "CASE", added)).commitBefore(() -> write(s, move(s, "task", task, TARGET)));

        assertThat(s.bean(TestScopeRepository.class).links(s.projectId(), new Owner("TASK", task))).hasSize(2)
                .allSatisfy(link -> assertThat(link.milestoneId()).isEqualTo(milestoneId(s, TARGET)));
        assertThat(members(s, task)).containsExactly(stays);
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(added);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10756")
    @Test
    @DisplayName("a link added to the milestone that a scope is being moved from waits for the move and is refused, so no scope "
            + "reads two milestones")
    void aLinkToTheLeftMilestoneMeetsTheMove(Scenario s) throws Exception {
        milestones(s);
        String stays = TestRuns.newCase(s, "l::stays", OLD, TARGET).id();
        String late = TestRuns.newCase(s, "l::late", OLD).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays));

        Optional<ErrorCode> added = held(s, move(s, "task", task, TARGET))
                .commitAgainst(() -> write(s, add(s, task, OLD, "INCLUDE", "CASE", late)));

        assertThat(added).contains(ValidationCode.VALIDATION_FAILED);
        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, TARGET));
        assertThat(members(s, task)).containsExactly(stays);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10757")
    @Test
    @DisplayName("a move that meets the unlinking of a case from the target milestone waits for it and lists the case")
    void aMoveSeesACaseUnlinkedMeanwhile(Scenario s) throws Exception {
        milestones(s);
        String stays = TestRuns.newCase(s, "u::stays", OLD, TARGET).id();
        String leaves = TestRuns.newCase(s, "u::leaves", OLD, TARGET).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", leaves));

        held(s, unlinkCase(s, leaves, TARGET)).commitBefore(() -> write(s, move(s, "task", task, TARGET)));

        assertThat(members(s, task)).containsExactly(stays);
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(leaves);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10758")
    @Test
    @DisplayName("a case unlinked from the target milestone while a scope is moved there waits for the move and is then listed as "
            + "taken out of the moved scope")
    void aCaseUnlinkedDuringAMoveIsListed(Scenario s) throws Exception {
        milestones(s);
        String stays = TestRuns.newCase(s, "d::stays", OLD, TARGET).id();
        String leaves = TestRuns.newCase(s, "d::leaves", OLD, TARGET).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", leaves));

        held(s, move(s, "task", task, TARGET)).commitBefore(() -> write(s, unlinkCase(s, leaves, TARGET)));

        assertThat(members(s, task)).containsExactly(stays);
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(leaves);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10759")
    @Test
    @DisplayName("a move that meets the close of its target milestone waits for it and is refused with MILESTONE_NOT_ACTIVE; the "
            + "scope stays as it was")
    void aMoveMeetsTheCloseOfItsTarget(Scenario s) throws Exception {
        milestones(s);
        String one = TestRuns.newCase(s, "k::one", OLD, TARGET).id();
        String task = finishedTask(s, one, "k::one");
        HeldTransaction<Boolean> closing = HeldTransaction.start(s.ctx(), () -> {
            close(s, TARGET);
            return true;
        });

        Optional<ErrorCode> moved = closing.commitAgainst(() -> write(s, move(s, "task", task, TARGET)));

        assertThat(moved).contains(TransitionCode.MILESTONE_NOT_ACTIVE);
        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, OLD));
        assertThat(members(s, task)).containsExactly(one);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10760")
    @Test
    @DisplayName("the close of a milestone that a scope is being moved into waits for the move, and the closed milestone has the "
            + "scope with its cases")
    void theCloseOfTheTargetWaitsForTheMove(Scenario s) throws Exception {
        milestones(s);
        String one = TestRuns.newCase(s, "w::one", OLD, TARGET).id();
        String task = finishedTask(s, one, "w::one");

        held(s, move(s, "task", task, TARGET)).commitBefore(() -> {
            close(s, TARGET);
            return true;
        });

        assertThat(s.bean(MilestoneRepository.class).find(s.projectId(), TARGET).orElseThrow().status())
                .isEqualTo(MilestoneStatus.CLOSED);
        assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, TARGET));
        assertThat(members(s, task)).containsExactly(one);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWF01")
    @Test
    @DisplayName("a batch that moves a scope pins the summaries of the milestone it leaves and of its target in the order of "
            + "their ids, whichever of the two it leaves: while it waits for the first it does not hold the second")
    void aBatchMovePinsBothMilestonesInOneOrder(Scenario s) throws Exception {
        milestones(s);
        String one = TestRuns.newCase(s, "o::one", OLD, TARGET).id();
        List<String> ascending = Stream.of(OLD, TARGET).sorted(Comparator.comparing(name -> milestoneId(s, name))).toList();
        String low = ascending.getFirst();
        String high = ascending.getLast();

        for (List<String> direction : List.of(List.of(low, high), List.of(high, low))) {
            String task = task(s, OLD, TARGET);
            write(s, add(s, task, direction.getFirst(), "INCLUDE", "CASE", one));
            HeldTransaction<String> holding = HeldTransaction.start(s.ctx(),
                    () -> summaryRows(s, low, "FOR UPDATE").getFirst());
            int holder = holding.awaitHeld();
            Future<List<WriteResult>> moving = Parallel.start(() -> write(s, move(s, "task", task, direction.getLast())));
            try {
                LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
                assertThat(s.ctx().tx(() -> summaryRows(s, high, "FOR UPDATE SKIP LOCKED")))
                        .as("from %s to %s", direction.getFirst(), direction.getLast()).hasSize(1);
            } finally {
                holding.release();
            }
            moving.get(60, TimeUnit.SECONDS);

            assertThat(linkedMilestones(s, task)).containsExactly(milestoneId(s, direction.getLast()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWF02")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"a link added to the scope", "the case linked to the milestone",
            "all active cases linked to the milestone"})
    @DisplayName("a case that a scope lost in one milestone and gets back in another, after it was moved there, leaves the "
            + "taken-out list of the first one too, while what the milestone itself lost stays")
    void aCaseThatComesBackElsewhereLeavesTheList(String how, Scenario s) {
        milestones(s);
        String stays = TestRuns.newCase(s, "b::stays", OLD, TARGET).id();
        String back = TestRuns.newCase(s, "b::back", OLD).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", back));
        String oldId = milestoneId(s, OLD);
        String targetId = milestoneId(s, TARGET);
        TestRuns.unlink(s, "b::back", oldId);
        moved(s, task, TARGET);
        TestScopeDropRepository drops = s.bean(TestScopeDropRepository.class);
        assertThat(drops.ofMilestone(oldId, List.of(back))).extracting(d -> d.owner().entity())
                .containsExactly("MILESTONE", "TASK");
        BatchOpInput.Link linkBack = new BatchOpInput.Link("test_case_milestone", back, targetId, Scenario.REASON, false);

        switch (how) {
            case "a link added to the scope" -> {
                write(s, new BatchOpInput.TestLink(s.projectId(), "task", task, "remove", null, null, null, null, null, null,
                        2, Scenario.REASON));
                write(s, linkBack);
                write(s, add(s, task, TARGET, "INCLUDE", "CASE", back));
            }
            case "the case linked to the milestone" -> write(s, linkBack);
            default -> s.bean(ConsoleTestService.class).bulkLinkActiveCases(TestOwners.OWNER, s.projectId(), targetId,
                    Scenario.uuid());
        }

        assertThat(members(s, task)).containsExactlyInAnyOrder(stays, back);
        assertThat(drops.ofMilestone(oldId, List.of(back))).extracting(d -> d.owner().entity()).containsExactly("MILESTONE");
        assertThat(drops.ofMilestone(targetId, List.of(back))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWF07")
    @Test
    @DisplayName("a move of the scope of verified work keeps nothing for a reviewer, as a change of its links does")
    void aMoveOfVerifiedWorkKeepsNothingAsDropped(Scenario s) {
        milestones(s);
        String stays = TestRuns.newCase(s, "v::stays", OLD, TARGET).id();
        String onlyOld = TestRuns.newCase(s, "v::only_old", OLD).id();
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", stays), add(s, task, OLD, "INCLUDE", "CASE", onlyOld));
        TestRuns.publish(s, OLD, "PASS", "v::stays", "v::only_old");
        finish(s, task);
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("task", task, s.task(task).version(), "VERIFIED", Scenario.EVIDENCE)));

        WriteResult.TestLinkResult result = moved(s, task, TARGET);

        assertThat(result.dropped()).containsExactly(onlyOld);
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
    }

    /** The id of the summary row of the milestone, as far as {@code lock} gives it to this transaction. */
    private static List<String> summaryRows(Scenario s, String milestone, String lock) {
        return s.ctx().jdbc().sql("SELECT milestone_id FROM test_ms_summary WHERE project_id = :project "
                + "AND milestone_id = :milestone " + lock).param("project", s.projectId())
                .param("milestone", milestoneId(s, milestone)).query(String.class).list();
    }

    private static HeldTransaction<List<WriteResult>> held(Scenario s, BatchOpInput operation) {
        return HeldTransaction.start(s.ctx(), () -> write(s, operation));
    }

    private static BatchOpInput.Link unlinkCase(Scenario s, String caseId, String milestone) {
        return new BatchOpInput.Link("test_case_milestone", caseId, milestoneId(s, milestone), Scenario.REASON, true);
    }

    /** A verified task of the old and the target milestone, whose case passed in both, so either milestone can be closed. */
    private static String finishedTask(Scenario s, String caseId, String title) {
        String task = task(s, OLD, TARGET);
        write(s, add(s, task, OLD, "INCLUDE", "CASE", caseId));
        TestRuns.publish(s, OLD, "PASS", title);
        TestRuns.publish(s, TARGET, "PASS", title);
        finish(s, task);
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("task", task, s.task(task).version(), "VERIFIED", Scenario.EVIDENCE)));
        return task;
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
