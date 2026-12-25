// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.veridger.apptest.Refusals.refusal;
import java.util.stream.Stream;
import org.veridger.application.write.SaveCommand;
import org.veridger.testing.TestOwners;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.IssueId;
import org.veridger.testing.database.LockWaits;

/**
 * SVC-RACE-01 and SVC-RACE-07: two writes on two connections, the first held open until the database shows the second waiting for
 * it, committed on the PostgreSQL of the test PC.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class RaceTest {

    /** A move of the record (at version 1) to {@code project} that is not committed yet. */
    private static HeldTransaction<SaveResult> uncommittedMove(Scenario s, String mover, String entity, String id,
            String project) {
        return HeldTransaction.start(s.ctx(), () -> s.bean(SaveService.class).save(mover,
                s.edit(entity, id, 1, Map.of("project_id", project))));
    }

    /** The issue whose cases a merge moves, the issue it is merged into and an author that may record a case. */
    private record MergeAgainstCase(String source, String target, String caseAuthor) {

        static MergeAgainstCase create(Scenario s) {
            return new MergeAgainstCase(s.newIssue("source").id(), s.newIssue("target").id(), s.actorWith("issue"));
        }

        WriteResult.TransitionResult merge(Scenario s) {
            return MergeFixture.merge(s, source, 1, target);
        }

        WriteResult.RecordCaseResult recordCase(Scenario s) {
            return s.bean(RecordCaseService.class).recordCase(caseAuthor, new RecordCaseCommand(Scenario.uuid(), source, "seen",
                    Scenario.REASON, null, null, null));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8518")
    @Test
    @DisplayName("SVC-RACE-01 (a): a merge that is not committed yet makes the case wait, then the case is refused")
    void race01_mergeFirst(Scenario s) throws Exception {
        MergeAgainstCase race = MergeAgainstCase.create(s);
        HeldTransaction<?> merge = HeldTransaction.start(s.ctx(), () -> race.merge(s));

        assertThat(merge.commitBefore(() -> Expect.outcome(() -> race.recordCase(s)))).contains(TransitionCode.MERGED_ISSUE);
        assertThat(s.bean(IssueCaseRepository.class).findByIssueIdOrderById(IssueId.of(race.source()))).isEmpty();
        assertThat(s.issue(race.source()).status()).isEqualTo(IssueStatus.MERGED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8519")
    @Test
    @DisplayName("SVC-RACE-01 (b): a case that is not committed yet makes the merge wait, the case then belongs to the target")
    void race01_caseFirst(Scenario s) throws Exception {
        MergeAgainstCase race = MergeAgainstCase.create(s);
        HeldTransaction<WriteResult.RecordCaseResult> recording = HeldTransaction.start(s.ctx(), () -> race.recordCase(s));

        var mergeResult = recording.commitBefore(() -> race.merge(s));
        var caseResult = recording.release();
        assertThat(s.issue(race.source()).status()).isEqualTo(IssueStatus.MERGED);
        assertThat(s.bean(IssueCaseRepository.class).findByIssueIdOrderById(IssueId.of(race.source()))).hasSize(1);
        assertThat(caseResult.historyId()).as("the case was recorded before the merge").isLessThan(
                mergeResult.historyId());
        assertThat(s.history(HistoryEntity.ISSUE, race.source()).stream().filter(h -> h.op() == HistoryOp.TRANSITION)
                .mapToLong(h -> Objects.requireNonNull(h.id())).max().orElseThrow()).isEqualTo(mergeResult.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8527")
    @Test
    @DisplayName("SVC-RACE-07: a revocation waits for a write that holds the grant, afterwards nothing is accepted")
    void race07_revokeWaitsForTheWrite(Scenario s) throws Exception {
        String actor = s.actorWith("issue_create");
        HeldTransaction<SaveResult> writing = HeldTransaction.start(s.ctx(), () -> s.bean(SaveService.class).save(actor,
                s.create("issue", null, s.issueFields("held"))));
        int revoked = writing.commitBefore(() -> s.bean(GrantService.class).revoke(new RevokeCommand(actor, null, null),
                TestOwners.OWNER));
        assertThat(writing.release().version()).isEqualTo(1);
        assertThat(revoked).isEqualTo(1);
        Expect.fails(() -> s.bean(SaveService.class).save(actor, s.create("issue", null, s.issueFields("late"))),
                TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.issueCountInProject()).as("the write that came first stays, the late one left nothing").isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8528")
    @Test
    @DisplayName("SVC-RACE-07: a write that waits for a revocation is refused when the revocation is done, and leaves nothing")
    void race07_theWriteWaitsForTheRevocation(Scenario s) throws Exception {
        String actor = s.actorWith("issue_create");
        SaveCommand command = s.create("issue", null, s.issueFields("late"));
        long history = s.historyCount();
        HeldTransaction<Integer> revoking = HeldTransaction.start(s.ctx(), () -> s.bean(GrantService.class)
                .revoke(new RevokeCommand(actor, null, null), TestOwners.OWNER));
        assertThat(revoking.commitAgainst(() -> s.bean(SaveService.class).save(actor, command)))
                .contains(TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.issueCountInProject()).isZero();
        assertThat(s.historyCount()).isEqualTo(history);
        assertThat(s.requestReceiptCountForKey(command.operationKey())).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8531")
    @Test
    @DisplayName("REM-001: linking a free-text task across a concurrent uncommitted move to another project re-authorizes after the move and fails SESSION_NOT_GRANTED")
    void rem001_linkWaitsAndRechecksMovedProject(Scenario s) throws Exception {
        String p2 = s.otherProject();
        String mover = s.actorWith("issue", "task");
        s.grant(mover, p2, "issue", "task");
        String p1Only = s.actorWith("issue", "task");
        s.grant(p1Only, p2, "read");
        SaveResult i = s.newIssue("i1");
        SaveResult t = s.bean(SaveService.class).save(mover,
                s.create("task", "FREE-LINK-" + Scenario.uuid().substring(0, 8), s.taskFields("t1")));
        SaveResult c = s.newCriterion("c1", "r", "code");
        assertThat(uncommittedMove(s, mover, "task", t.id(), p2).commitAgainst(() -> s.bean(LinkService.class)
                .link(p1Only, new LinkCommand(Scenario.uuid(), "issue_task", i.id(), t.id(), Scenario.REASON, null))))
                .contains(TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM issue_task WHERE issue_id = ? AND task_id = ?").param(i.id()).param(t.id()).query(Long.class).single())
                .isZero();
        Expect.fails(() -> s.bean(LinkService.class).link(p1Only, new LinkCommand(Scenario.uuid(), "criterion_task",
                c.id(), t.id(), Scenario.REASON, null)), TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM criterion_link WHERE criterion_id = ?").param(c.id()).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8533")
    @Test
    @DisplayName("REM-005: an uncommitted A->B merge holds B so a concurrent B->A waits and fails MERGE_TARGET_INVALID")
    void rem005_uncommittedMutualMergeIsSerialized(Scenario s) throws Exception {
        SaveResult a = s.newIssue("skew-a");
        SaveResult b = s.newIssue("skew-b");
        HeldTransaction<?> first = HeldTransaction.start(s.ctx(), () -> MergeFixture.merge(s, a.id(), 1, b.id()));

        assertThat(first.commitAgainst(() -> MergeFixture.merge(s, b.id(), 1, a.id())))
                .contains(TransitionCode.MERGE_TARGET_INVALID);
        assertThat(s.issue(a.id()).status()).isEqualTo(IssueStatus.MERGED);
        assertThat(s.issue(b.id()).status()).isEqualTo(IssueStatus.OPEN);
        assertThat(s.issue(b.id()).mergedInto()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8534")
    @Test
    @DisplayName("REM-005: merging A into B across a concurrent B->VERIFIED transition cannot leave A merged into a VERIFIED issue without B seeing A")
    void rem005_mergeIntoConcurrentVerify(Scenario s) throws Exception {
        SaveResult a = s.newIssue("src");
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(), a.id(),
                "case on src", Scenario.REASON, null, null, null));
        SaveResult b = s.resolvedIssue("target");
        String reviewer = s.actorWith("verify");

        HeldTransaction<?> verifying = HeldTransaction.start(s.ctx(), () -> s.bean(ReviewService.class).review(reviewer,
                s.withEvidence(reviewer, s.move("issue", b.id(), 2L, "VERIFIED", Scenario.EVIDENCE))));

        assertThat(verifying.commitAgainst(() -> MergeFixture.merge(s, a.id(), 1, b.id())))
                .contains(TransitionCode.MERGE_TARGET_INVALID);
        assertThat(s.issue(a.id()).status()).isEqualTo(IssueStatus.OPEN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8535")
    @Test
    @DisplayName("REM-009: criterion_task pins task before milestone_criterion so concurrent task move blocks without AB-BA deadlock")
    void rem009_criterionTaskPinsTaskBeforeCriterionConcurrentWithMove(Scenario s) throws Exception {
        String p2 = s.otherProject();
        String mover = s.actorWith("task");
        s.grant(mover, p2, "task");
        String p1Only = s.actorWith("task");
        SaveResult c = s.newCriterion("c1", "r1", "code1");
        SaveResult t = s.bean(SaveService.class).save(mover,
                s.create("task", "FREE-RELINK-" + Scenario.uuid().substring(0, 8), s.taskFields("t1")));

        assertThat(uncommittedMove(s, mover, "task", t.id(), p2).commitAgainst(() -> s.bean(LinkService.class)
                .link(p1Only, new LinkCommand(Scenario.uuid(), "criterion_task", c.id(), t.id(), Scenario.REASON, null))))
                .contains(TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM criterion_link WHERE criterion_id = ?").param(c.id()).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8536")
    @Test
    @DisplayName("record_deliverable on a spec or task across a concurrent uncommitted move to another project re-authorizes after the move and fails SESSION_NOT_GRANTED")
    void r2Blocking3_recordDeliverableWaitsAndRechecksMovedProject(Scenario s) throws Exception {
        String p2 = s.otherProject();
        s.bean(org.veridger.application.admin.MilestoneService.class).add(p2, "m1", null);
        String mover = s.actorWith("spec", "task");
        s.grant(mover, p2, "spec", "task");
        String p1Only = s.actorWith("deliverable", "spec", "task");
        SaveResult spec = s.bean(SaveService.class).save(mover, s.create("spec",
                "FREE-SP-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", s.projectId(), "title", "movable spec")));
        SaveResult task = s.bean(SaveService.class).save(mover, s.create("task",
                "FREE-TK-" + Scenario.uuid().substring(0, 8), s.taskFields("movable task")));

        for (Map.Entry<String, String> target : List.of(Map.entry("spec", spec.id()), Map.entry("task", task.id()))) {
            String entity = target.getKey();
            assertThat(uncommittedMove(s, mover, entity, target.getValue(), p2).commitAgainst(() -> s
                    .bean(RecordDeliverableService.class).recordDeliverable(p1Only, s.withEvidence(p1Only,
                            s.justRead(new RecordDeliverableCommand(Scenario.uuid(), entity, target.getValue(), "code_change",
                                    Scenario.ref(entity.charAt(0)), Scenario.REASON, "repo/e2e", "summary", null, null, null,
                                    true))))))
                    .as(entity).contains(TrustCode.SESSION_NOT_GRANTED);
            assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_entity = ? AND target_id = ?")
                    .param(entity.toUpperCase(Locale.ROOT)).param(target.getValue()).query(Long.class).single())
                    .as(entity).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8537")
    @Test
    @DisplayName("save edit on spec, task, or criterion across a concurrent uncommitted move re-authorizes after the move and fails SESSION_NOT_GRANTED")
    void saveEditWaitsAndRechecksMovedProject(Scenario s) throws Exception {
        String p2 = s.otherProject();
        s.bean(org.veridger.application.admin.MilestoneService.class).add(p2, "m1", null);
        String mover = s.actorWith("spec", "task");
        s.grant(mover, p2, "spec", "task");
        String p1Only = s.actorWith("spec", "task");
        SaveResult spec = s.bean(SaveService.class).save(mover, s.create("spec",
                "FREE-SP-F1-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", s.projectId(), "title", "movable spec")));
        SaveResult task = s.bean(SaveService.class).save(mover, s.create("task",
                "FREE-TK-F1-" + Scenario.uuid().substring(0, 8), s.taskFields("movable task")));
        SaveResult criterion = s.newCriterion("FREE-CR-F1-" + Scenario.uuid().substring(0, 8), "m1", "c1");

        // Spec move vs edit
        assertThat(uncommittedMove(s, mover, "spec", spec.id(), p2).commitAgainst(() -> s.bean(SaveService.class)
                .save(p1Only, s.edit("spec", spec.id(), 1, Map.of("title", "unauthorized edit")))))
                .contains(TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.spec(spec.id()).title()).isEqualTo("movable spec");

        // Task move vs edit
        assertThat(uncommittedMove(s, mover, "task", task.id(), p2).commitAgainst(() -> s.bean(SaveService.class)
                .save(p1Only, s.edit("task", task.id(), 1, Map.of("title", "unauthorized edit")))))
                .contains(TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.task(task.id()).title()).isEqualTo("movable task");

        // Criterion move vs edit
        assertThat(uncommittedMove(s, mover, "criterion", criterion.id(), p2).commitAgainst(() -> s.bean(SaveService.class)
                .save(p1Only, s.edit("criterion", criterion.id(), 1, Map.of("criterion_text", "unauthorized edit")))))
                .contains(TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.criterion(criterion.id()).criterionText()).isNotEqualTo("unauthorized edit");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8538")
    @Test
    @DisplayName("(a): concurrent 2-node spec cycle A->B vs B->A serializes on project lock and never commits a cycle")
    void concurrentTwoNodeSpecCycleIsPrevented(Scenario s) throws Exception {
        // Tx1 sets A.parent = B (uncommitted), Tx2 of another author sets B.parent = A -> waits and fails VALIDATION_FAILED;
        // two edits of one author would wait for each other at the grant of this author, before the project is asked for
        SaveResult aHeld = s.newSpec("held-a");
        SaveResult bHeld = s.newSpec("held-b");
        String other = s.actorWith("spec");
        HeldTransaction<?> tx1 = HeldTransaction.start(s.ctx(), () -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("spec", aHeld.id(), 1, Map.of("parent_id", bHeld.id()))));
        assertThat(tx1.commitBefore(() -> catchThrowable(() -> s.bean(SaveService.class).save(other,
                s.edit("spec", bHeld.id(), 1, Map.of("parent_id", aHeld.id()))))))
                .satisfies(refusal("parent_id", ValidationReason.MUST_DIFFER_FROM, "id"));
        assertThat(Objects.requireNonNull(s.spec(aHeld.id()).parentId()).value()).isEqualTo(bHeld.id());
        assertThat(s.spec(bHeld.id()).parentId()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8540")
    @Test
    @DisplayName("(c): concurrent spec project move A(P1->P2) and attaching child B(P1, parent=A) serializes without cross-project parent")
    void concurrentSpecMoveAndAttachChildIsSerialized(Scenario s) throws Exception {
        String p2 = s.otherProject();
        String mover = s.actorWith("spec");
        s.grant(mover, p2, "spec");
        s.grant(Scenario.AUTHOR, p2, "read");

        // Case 1: move A(P1->P2) held uncommitted while Tx2 creates child B(P1, parent=A) and Tx3 edits C(P1, parent=A)
        SaveResult a1 = s.bean(SaveService.class).save(mover, s.create("spec",
                "FREE-M1-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", s.projectId(), "title", "movable parent")));
        SaveResult c1 = s.newSpec("existing-c1");
        HeldTransaction<SaveResult> moving = uncommittedMove(s, mover, "spec", a1.id(), p2);
        int movePid = moving.awaitHeld();

        Future<Throwable> creatingChild = Parallel.start(() -> catchThrowable(() -> s.bean(SaveService.class)
                .save(Scenario.AUTHOR, s.create("spec", "FREE-CH-" + Scenario.uuid().substring(0, 8),
                        Map.of("project_id", s.projectId(), "title", "child", "parent_id", a1.id())))));
        Future<Throwable> reparenting = Parallel.start(() -> catchThrowable(() -> s.bean(SaveService.class)
                .save(Scenario.AUTHOR, s.edit("spec", c1.id(), 1, Map.of("parent_id", a1.id())))));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), movePid);
        moving.release();
        assertThat(creatingChild.get(60, TimeUnit.SECONDS)).satisfies(refusal("parent_id", ValidationReason.MUST_MATCH, s.projectId()));
        assertThat(reparenting.get(60, TimeUnit.SECONDS)).satisfies(refusal("parent_id", ValidationReason.MUST_MATCH, s.projectId()));
        assertThat(s.spec(a1.id()).projectId().value()).isEqualTo(p2);
        assertThat(s.spec(c1.id()).parentId()).isNull();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM spec WHERE parent_id = ?").param(a1.id()).query(Long.class).single()).isZero();

        // Case 2: attach child held uncommitted while Tx2 attempts to move A(P1->P2) -> move waits and fails PROJECT_MOVE_FORBIDDEN
        SaveResult a2 = s.bean(SaveService.class).save(mover, s.create("spec",
                "FREE-M2-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", s.projectId(), "title", "movable parent 2")));
        HeldTransaction<?> attaching = HeldTransaction.start(s.ctx(), () -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", "FREE-CH2-" + Scenario.uuid().substring(0, 8),
                        Map.of("project_id", s.projectId(), "title", "child 2", "parent_id", a2.id()))));
        assertThat(attaching.commitBefore(() -> Expect.outcome(() -> s.bean(SaveService.class).save(mover,
                s.edit("spec", a2.id(), 1, Map.of("project_id", p2))))))
                .contains(TransitionCode.PROJECT_MOVE_FORBIDDEN);
        assertThat(s.spec(a2.id()).projectId().value()).isEqualTo(s.projectId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8543")
    @Test
    @DisplayName("concurrent spec project move past hierarchy pin returns sealed CONCURRENT_MODIFICATION before stale grant check")
    void specHierarchyPinRaceReturnsSealedConcurrentModificationBeforeStaleGrantCheck(Scenario s) throws Exception {
        String p1 = s.projectId();
        String p2 = s.otherProject();
        String p3 = s.otherProject();
        // Order pLow < pMid < pHigh so moving spec from pMid -> pLow while another tx attempts hierarchy edit on pMid
        // exercises the exact !pinned branch (movedProject < maxPinned).
        List<String> sorted = Stream.of(p1, p2, p3).sorted().toList();
        String pLow = sorted.get(0);
        String pMid = sorted.get(1);
        String pHigh = sorted.get(2);

        String mover = s.actorWith("spec");
        s.grant(mover, p2, "spec");
        s.grant(mover, p3, "spec");

        // Editor has spec grant on pMid and pHigh, intentionally NOT on pLow: if !pinned ran after gate.authorizeAll,
        // this would misreport SESSION_NOT_GRANTED on pLow (or raw IllegalStateException -> INTERNAL_ERROR).
        String editor = s.actorWith("task");
        s.grant(editor, pMid, "spec");
        s.grant(editor, pHigh, "spec");

        SaveService save = s.bean(SaveService.class);
        SaveResult spec = save.save(mover, s.create("spec",
                "FREE-HIER-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", pMid, "title", "hierarchy-spec")));

        // Hold move pMid -> pLow uncommitted (locks project pLow then pMid, updates spec.project_id = pLow).
        HeldTransaction<SaveResult> moving = uncommittedMove(s, mover, "spec", spec.id(), pLow);

        // Editor starts hierarchy edit pMid -> pHigh: sees committed project pMid, blocks trying to pin project pMid
        // until mover commits pMid -> pLow, then pinSpecInProject(spec, pMid) fails and movedProject=pLow < maxPinned=pHigh.
        assertThat(moving.commitBefore(() -> Expect.outcome(() -> save.save(editor,
                s.edit("spec", spec.id(), 1, Map.of("project_id", pHigh))))))
                .contains(ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(s.spec(spec.id()).projectId().value()).isEqualTo(pLow);
    }
}
