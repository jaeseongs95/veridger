// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.Snapshot;
import org.veridger.application.read.DetailService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Parallel.Outcome;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;

/** SVC-BEF-01 to SVC-BEF-11: {@code before_data}, the full row as it was replaced (SVC-BEF-12 is in the read test). */
@VeridgerKind("INT")
@LedgerServiceTest
class BeforeDataTest {

    private HistoryEntry row(Scenario s, long historyId) {
        return s.historyRow(historyId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8115")
    @Test
    @DisplayName("SVC-BEF-01: a created row, a case, a link and a new deliverable have no before_data")
    void bef01_createsHaveNone(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveResult sp = s.newSpec("sp");
        SaveResult t = s.newTask("t");
        SaveResult c = s.newCriterion("1", "r", "c");
        long caseRow = s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(),
                i.id(), "seen", Scenario.REASON, null, null, null)).historyId();
        long linkRow = s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task",
                i.id(), t.id(), Scenario.REASON, null)).historyId();
        long deliverableRow = s.deliver(Scenario.AUTHOR, i.id(), Scenario.ref('a')).historyId();
        List<Long> all = List.of(i.historyId(), sp.historyId(), t.historyId(), c.historyId(), caseRow, linkRow,
                deliverableRow);
        assertThat(all).allSatisfy(id -> assertThat(row(s, id).beforeData()).isNull());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8116")
    @Test
    @DisplayName("SVC-BEF-02: an issue edit keeps the whole previous row")
    void bef02_issueEdit(Scenario s) {
        SaveResult i = s.newIssue("i");
        Snapshot.IssueRow expected = Snapshot.IssueRow.of(s.issue(i.id()));
        s.ctx().clock().set(java.time.Instant.parse("2026-11-05T15:00:00Z"));
        SaveResult edited = s.bean(SaveService.class).save(Scenario.ISSUE_ONLY, s.edit("issue", i.id(), 1,
                Map.of("title", "new title")));
        Snapshot.IssueRow before = s.before(edited.historyId(), Snapshot.IssueRow.class);
        assertThat(before).isEqualTo(expected);
        assertThat(before.version()).isEqualTo(1);
        assertThat(before.createdBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.changes(edited.historyId()).entries()).containsKey("title");
        assertThat(Snapshot.IssueRow.of(s.issue(i.id()))).isNotEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8117")
    @Test
    @DisplayName("SVC-BEF-03: spec, task and criterion edits keep the previous row")
    void bef03_specTaskAndCriterionEdits(Scenario s) {
        SaveResult sp = s.newSpec("sp");
        SaveResult t = s.newTask("t");
        SaveResult c = s.newCriterion("1", "r", "c");
        Snapshot.SpecRow spec = Snapshot.SpecRow.of(s.spec(sp.id()));
        Snapshot.TaskRow task = Snapshot.TaskRow.of(s.task(t.id()));
        Snapshot.CriterionRow criterion = Snapshot.CriterionRow.of(s.bean(CriterionRepository.class)
                .findById(CriterionId.of(c.id())).orElseThrow(), s.criterionMilestone(c.id()));
        SaveResult specEdit = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("spec", sp.id(), 1,
                Map.of("title", "sp2")));
        SaveResult taskEdit = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", t.id(), 1,
                Map.of("title", "t2")));
        SaveResult criterionEdit = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("criterion", c.id(), 1,
                Map.of("criterion_text", "changed")));
        assertThat(s.before(specEdit.historyId(), Snapshot.SpecRow.class)).isEqualTo(spec);
        assertThat(s.before(taskEdit.historyId(), Snapshot.TaskRow.class)).isEqualTo(task);
        assertThat(s.before(criterionEdit.historyId(), Snapshot.CriterionRow.class)).isEqualTo(criterion);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8118")
    @Test
    @DisplayName("SVC-BEF-04: transitions keep the previous state and version, leaving MERGED keeps merged_into")
    void bef04_transitions(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveResult target = s.newIssue("target");
        var merged = MergeFixture.merge(s, i.id(), 1, target.id());
        Snapshot.IssueRow beforeMerge = s.before(merged.historyId(), Snapshot.IssueRow.class);
        assertThat(beforeMerge.status()).isEqualTo("OPEN");
        assertThat(beforeMerge.version()).isEqualTo(1);
        var reopened = s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("issue", i.id(), 2, "OPEN",
                null));
        Snapshot.IssueRow beforeReopen = s.before(reopened.historyId(), Snapshot.IssueRow.class);
        assertThat(beforeReopen.status()).isEqualTo("MERGED");
        assertThat(beforeReopen.mergedInto()).isEqualTo(target.id());
        SaveResult sp = s.newSpec("sp");
        var specActive = s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("spec", sp.id(), 1, "ACTIVE",
                null));
        assertThat(s.before(specActive.historyId(), Snapshot.SpecRow.class).status()).isEqualTo("PLANNED");
        SaveResult t = s.newTask("t");
        var active = s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("task", t.id(), 1, "ACTIVE",
                null));
        assertThat(s.before(active.historyId(), Snapshot.TaskRow.class).state()).isEqualTo("PLANNED");
        SaveResult c = s.newCriterion("1", "r", "c");
        var met = s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, s.move("criterion", c.id(), 1, "MET",
                Scenario.EVIDENCE)));
        assertThat(s.before(met.historyId(), Snapshot.CriterionRow.class).state()).isEqualTo("UNKNOWN");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8119")
    @Test
    @DisplayName("SVC-BEF-05: a first deliverable: the deliverable row has none, the issue transition keeps the OPEN row")
    void bef05_firstDeliverable(Scenario s) {
        SaveResult i = s.newIssue("i");
        Snapshot.IssueRow open = Snapshot.IssueRow.of(s.issue(i.id()));
        RecordDeliverableResult deliverable = s.deliver(Scenario.AUTHOR, i.id(), Scenario.ref('a'));
        assertThat(row(s, deliverable.historyId()).beforeData()).isNull();
        assertThat(s.before(Objects.requireNonNull(deliverable.transitionHistoryId()), Snapshot.IssueRow.class))
                .isEqualTo(open);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8120")
    @Test
    @DisplayName("SVC-BEF-05: a new deliverable by another session on a completed issue changes neither its state nor its owner, so the issue has no row for it")
    void bef05_anotherSession(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        Snapshot.IssueRow resolved = Snapshot.IssueRow.of(s.issue(i.id()));
        RecordDeliverableResult second = s.deliver(Scenario.REVIEWER, i.id(), Scenario.ref('b'));
        assertThat(second.transitionHistoryId()).isNull();
        Snapshot.IssueRow after = Snapshot.IssueRow.of(s.issue(i.id()));
        assertThat(after.ownerActorId()).isEqualTo(resolved.ownerActorId()).isEqualTo(Scenario.AUTHOR);
        assertThat(after.status()).isEqualTo(resolved.status());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8121")
    @Test
    @DisplayName("SVC-BEF-05: a check update keeps the old deliverable row")
    void bef05_checkUpdate(Scenario s) {
        SaveResult i = s.newIssue("i");
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "issue", i.id(), "code_change", Scenario.ref('a'), Scenario.REASON, "repo/e2e",
                "Deliverable summary", "ci-1", "failed", null, null)));
        Snapshot.DeliverableRow old = Snapshot.DeliverableRow.of(s.bean(DeliverableRepository.class)
                .findByTargetEntityAndTargetIdAndKindAndDeliverableRefAndLocationKey(DeliverableTarget.ISSUE, i.id(),
                        CodeValue.of("code_change"), Scenario.ref('a'),
                        org.veridger.domain.model.Deliverable.locationKeyOf("repo/e2e"))
                .orElseThrow());
        RecordDeliverableResult update = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(), "code_change", Scenario.ref('a'),
                        Scenario.REASON, "repo/e2e", "Deliverable summary", "ci-1", "passed", null, null)));
        assertThat(s.before(update.historyId(), Snapshot.DeliverableRow.class)).isEqualTo(old);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8122")
    @Test
    @DisplayName("SVC-BEF-05: mark_done=false changes neither the state nor the owner of the issue, so the issue has no row for it")
    void bef05_noMark(Scenario s) {
        SaveResult i = s.newIssue("i");
        RecordDeliverableResult deliverable = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(), "code_change", Scenario.ref('a'),
                        Scenario.REASON, "repo/e2e", "Deliverable summary", null, null, null, false)));
        assertThat(deliverable.transitionHistoryId()).isNull();
        assertThat(s.issue(i.id()).ownerActorId()).isNull();
        assertThat(s.bean(DetailService.class).issue(i.id()).ownerActorId()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8123")
    @Test
    @DisplayName("SVC-BEF-06: an unlink keeps the removed link row")
    void bef06_unlink(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveResult t = s.newTask("t");
        var linked = s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task",
                i.id(), t.id(), Scenario.REASON, null));
        var unlinked = s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task",
                i.id(), t.id(), Scenario.REASON, true));
        assertThat(row(s, linked.historyId()).beforeData()).isNull();
        assertThat(s.before(unlinked.historyId(), Snapshot.IssueTaskRow.class)).isEqualTo(
                new Snapshot.IssueTaskRow(i.id(), t.id(), Scenario.AUTHOR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8124")
    @Test
    @DisplayName("SVC-BEF-07: a case or a correction has none, and the case counter is no modification")
    void bef07_caseCounterIsNoModification(Scenario s) {
        SaveResult i = s.newIssue("i");
        var issue = s.issue(i.id());
        long issueHistory = s.history(HistoryEntity.ISSUE, i.id()).size();
        var recorded = s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(),
                i.id(), "seen", Scenario.REASON, null, null, null));
        var corrected = s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(),
                recorded.historyId(), Scenario.REASON));
        assertThat(row(s, recorded.historyId()).beforeData()).isNull();
        assertThat(row(s, corrected.historyId()).beforeData()).isNull();
        var after = s.issue(i.id());
        assertThat(after.caseSeq()).isEqualTo(issue.caseSeq() + 1);
        assertThat(after.version()).isEqualTo(issue.version());
        assertThat(after.updatedAt()).isEqualTo(issue.updatedAt());
        assertThat(s.history(HistoryEntity.ISSUE, i.id())).hasSize((int) issueHistory);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8125")
    @Test
    @DisplayName("SVC-BEF-08: a write that fails after the row update leaves no history, no receipt, no change")
    void bef08_rollback(Scenario s) {
        SaveResult i = s.newIssue("i");
        long history = s.historyCount();
        long receipts = s.requestReceiptCount();
        long counter = s.historyIssuedNo();
        String operationKey = Scenario.uuid();
        assertThatThrownBy(() -> s.ctx().tx(() -> {
            s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(operationKey, "issue", i.id(), 1L,
                    Fields.of("title", "rolled back"), Scenario.REASON));
            throw new IllegalStateException("after the row update");
        })).isInstanceOf(IllegalStateException.class).hasMessage("after the row update");
        assertThat(s.historyCount()).isEqualTo(history);
        assertThat(s.requestReceiptCount()).isEqualTo(receipts);
        assertThat(s.historyIssuedNo()).isEqualTo(counter);
        assertThat(s.issue(i.id()).title()).isEqualTo("i");
        assertThat(s.issue(i.id()).version()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8126")
    @Test
    @DisplayName("SVC-BEF-09: two edits with the same expected version: one wins with the old row, one conflicts")
    void bef09_race(Scenario s) {
        SaveResult i = s.newIssue("i");
        List<Callable<SaveResult>> calls = List.of(
                () -> s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 1,
                        Map.of("title", "from author"))),
                () -> s.bean(SaveService.class).save(Scenario.ISSUE_ONLY, s.edit("issue", i.id(), 1,
                        Map.of("title", "from the other"))));
        List<Outcome<SaveResult>> outcomes = Parallel.all(calls);
        Outcome<SaveResult> winner = outcomes.stream().filter(Outcome::succeeded).findFirst().orElseThrow();
        assertThat(outcomes.stream().filter(o -> !o.succeeded())).hasSize(1).allSatisfy(o -> assertThat(
                ((LedgerException) Objects.requireNonNull(o.failure())).code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
        assertThat(s.before(Objects.requireNonNull(winner.value()).historyId(), Snapshot.IssueRow.class).version())
                .isEqualTo(1);
        assertThat(s.history(HistoryEntity.ISSUE, i.id()).stream().filter(h -> h.op() == HistoryOp.EDIT)).hasSize(1);
        assertThat(s.issue(i.id()).version()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8127")
    @Test
    @DisplayName("SVC-BEF-10: a replay of an edit writes no second history row")
    void bef10_replay(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveCommand edit = new SaveCommand(Scenario.uuid(), "issue", i.id(), 1L, Fields.of("title", "x"),
                Scenario.REASON);
        s.bean(SaveService.class).save(Scenario.AUTHOR, edit);
        long rows = s.history(HistoryEntity.ISSUE, i.id()).size();
        s.bean(SaveService.class).save(Scenario.AUTHOR, edit);
        assertThat(s.history(HistoryEntity.ISSUE, i.id())).hasSize((int) rows);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8128")
    @Test
    @DisplayName("SVC-BEF-11: 4000 Korean characters are stored in before_data exactly")
    void bef11_koreanText(Scenario s) {
        String symptom = "가나다라".repeat(1000);
        var fields = s.issueFields("i");
        fields.put("symptom", symptom);
        SaveResult i = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields));
        SaveResult edited = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 1,
                Map.of("title", "new")));
        assertThat(s.before(edited.historyId(), Snapshot.IssueRow.class).symptom()).isEqualTo(symptom);
    }
}
