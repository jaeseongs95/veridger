// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.Rows;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;

/**
 * VRF-002 to VRF-050, VRF-052, F6: verified items (issue, spec, task, criterion) refuse edits, deliverables,
 * cases, and merges until reopened by a reviewer, and independent verification blocks every contributor/amender/owner.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class VerifyRulesTest {

    private record State(long version, String status, @Nullable String owner, long deliverables, long history,
            long historyCounter) {
    }

    private static State state(Scenario s, String issueId) {
        var issue = s.issue(issueId);
        return new State(issue.version(), issue.status().name(),
                issue.ownerActorId() == null ? null : issue.ownerActorId().value(),
                s.issueDeliverableCount(issueId),
                s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE entity_id LIKE ?").param(issueId + "%").query(Long.class).single(),
                s.historyIssuedNo());
    }

    private static RecordDeliverableCommand deliverable(String targetEntity, String targetId, String ref,
            @Nullable String checkRef, @Nullable String checkResult, @Nullable Boolean mark) {
        return new RecordDeliverableCommand(Scenario.uuid(), targetEntity, targetId, "code_change", ref,
                Scenario.REASON, "repo/e2e", "summary", checkRef, checkResult, null, mark);
    }

    private static RecordDeliverableCommand deliverable(String issue, String ref, @Nullable String checkRef,
            @Nullable String checkResult, @Nullable Boolean mark) {
        return deliverable("issue", issue, ref, checkRef, checkResult, mark);
    }

    private static TransitionResult review(Scenario s, String actor, String entity, String id, long version, String to) {
        return s.bean(ReviewService.class).review(actor, s.withEvidence(actor, s.move(entity, id, version, to, Scenario.EVIDENCE)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8822")
    @Test
    @DisplayName("VRF-002: record_deliverable of a VERIFIED issue (a new deliverable, check update, no mark) is VERIFIED_ENTITY and writes nothing")
    void vrf002_recordDeliverableIsRefused(Scenario s) {
        SaveResult i = s.verifiedIssue("i");
        State before = state(s, i.id());
        assertThat(before.status()).isEqualTo("VERIFIED");
        String recorder = s.actorWith("deliverable");
        List<RecordDeliverableCommand> refused = List.of(
                deliverable(i.id(), Scenario.ref('b'), null, null, null),
                deliverable(i.id(), Scenario.ref('a'), "ci-1", "passed", null),
                deliverable(i.id(), Scenario.ref('c'), null, null, false));
        for (RecordDeliverableCommand command : refused) {
            LedgerException e = Expect.failure(() -> s.bean(RecordDeliverableService.class)
                    .recordDeliverable(recorder, s.withEvidence(recorder, command)), TransitionCode.VERIFIED_ENTITY);
            assertThat(e.args()).containsExactly(i.id());
            assertThat(state(s, i.id())).isEqualTo(before);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8823")
    @Test
    @DisplayName("VRF-003: save of a VERIFIED issue (title, owner, unchanged values) is VERIFIED_ENTITY before NOTHING_CHANGES, a stale version is VERSION_CONFLICT first")
    void vrf003_saveIsRefused(Scenario s) {
        SaveResult i = s.verifiedIssue("i");
        State before = state(s, i.id());
        for (Map<String, String> fields : List.of(Map.of("title", "changed"),
                Map.of("owner_actor_id", "codex:someone"), Map.of("title", "i"))) {
            LedgerException e = Expect.failure(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                    s.edit("issue", i.id(), before.version(), fields)), TransitionCode.VERIFIED_ENTITY);
            assertThat(e.args()).containsExactly(i.id());
            assertThat(state(s, i.id())).isEqualTo(before);
        }
        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("issue", i.id(), before.version() + 40, Map.of("title", "changed"))),
                ConflictCode.VERSION_CONFLICT);
        assertThat(state(s, i.id())).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8824")
    @Test
    @DisplayName("F6: save and record_deliverable of a VERIFIED spec or task, and save of a MET/NOT_MET criterion, are refused with VERIFIED_ENTITY until reopened")
    void f6_verifiedSpecTaskAndCriterionRefuseEditsUntilReopened(Scenario s) {
        SaveResult sp = s.newSpec("sp");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move("spec", sp.id(), 1, "COMPLETED",
                Scenario.EVIDENCE)));
        review(s, Scenario.REVIEWER, "spec", sp.id(), 2, "VERIFIED");

        SaveResult t = s.newTask("t");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move("task", t.id(), 1, "COMPLETED",
                Scenario.EVIDENCE)));
        review(s, Scenario.REVIEWER, "task", t.id(), 2, "VERIFIED");

        SaveResult cMet = s.newCriterion("1", "m1", "c1");
        review(s, Scenario.REVIEWER, "criterion", cMet.id(), 1, "MET");
        SaveResult cNotMet = s.newCriterion("2", "m1", "c2");
        review(s, Scenario.REVIEWER, "criterion", cNotMet.id(), 1, "NOT_MET");

        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("spec", sp.id(), 3, Map.of("title", "edited"))), TransitionCode.VERIFIED_ENTITY);
        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable("spec", sp.id(), Scenario.ref('s'), null, null, null))), TransitionCode.VERIFIED_ENTITY);

        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("task", t.id(), 3, Map.of("title", "edited"))), TransitionCode.VERIFIED_ENTITY);
        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable("task", t.id(), Scenario.ref('t'), null, null, null))), TransitionCode.VERIFIED_ENTITY);

        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("criterion", cMet.id(), 2, Map.of("criterion_text", "edited"))), TransitionCode.VERIFIED_ENTITY);
        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("criterion", cNotMet.id(), 2, Map.of("criterion_text", "edited"))),
                TransitionCode.VERIFIED_ENTITY);

        review(s, Scenario.REVIEWER, "spec", sp.id(), 3, "ACTIVE");
        review(s, Scenario.REVIEWER, "task", t.id(), 3, "ACTIVE");
        review(s, Scenario.REVIEWER, "criterion", cMet.id(), 2, "UNKNOWN");

        assertThat(s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("spec", sp.id(), 4, Map.of("title", "reopened spec"))).version()).isEqualTo(5);
        assertThat(s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("task", t.id(), 4, Map.of("title", "reopened task"))).version()).isEqualTo(5);
        assertThat(s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("criterion", cMet.id(), 3, Map.of("criterion_text", "reopened criterion"))).version())
                .isEqualTo(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8825")
    @Test
    @DisplayName("VRF-004: a VERIFIED issue that a reviewer reopened takes record_deliverable and save again")
    void vrf004_reopenedIssueIsChangeableAgain(Scenario s) {
        SaveResult i = s.verifiedIssue("i");
        assertThat(review(s, Scenario.REVIEWER, "issue", i.id(), 3, "OPEN").to()).isEqualTo("OPEN");
        RecordDeliverableResult delivered = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(i.id(), Scenario.ref('b'), null, null, true)));
        assertThat(delivered.targetState()).isEqualTo("RESOLVED");
        SaveResult edited = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("issue", i.id(), delivered.version(), Map.of("title", "after the reopening")));
        assertThat(edited.version()).isEqualTo(delivered.version() + 1);
        assertThat(s.issue(i.id()).title()).isEqualTo("after the reopening");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8826")
    @Test
    @DisplayName("VRF-005: every status but VERIFIED takes record_deliverable and save as before, MERGED included")
    void vrf005_otherStatusesAreUnchanged(Scenario s) {
        SaveResult open = s.newIssue("open");
        SaveResult resolved = s.resolvedIssue("resolved");
        SaveResult notAnIssue = s.newIssue("not an issue");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move("issue", notAnIssue.id(), 1, "NOT_AN_ISSUE", Scenario.EVIDENCE)));
        SaveResult disputed = s.newIssue("disputed");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move("issue", disputed.id(), 1, "DISPUTED", Scenario.EVIDENCE)));
        SaveResult merged = s.newIssue("merged");
        MergeFixture.merge(s, merged.id(), 1, open.id());
        Map<SaveResult, IssueStatus> expected = Map.of(open, IssueStatus.RESOLVED,
                resolved, IssueStatus.RESOLVED, notAnIssue, IssueStatus.NOT_AN_ISSUE,
                disputed, IssueStatus.DISPUTED, merged, IssueStatus.MERGED);
        for (Map.Entry<SaveResult, IssueStatus> entry : expected.entrySet()) {
            String id = entry.getKey().id();
            s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                    s.withEvidence(Scenario.AUTHOR, deliverable(id, Scenario.ref('b'), null, null, true)));
            s.bean(SaveService.class).save(Scenario.AUTHOR,
                    s.edit("issue", id, s.issue(id).version(), Map.of("title", "edited " + id)));
            assertThat(s.issue(id).title()).isEqualTo("edited " + id);
            assertThat(s.issue(id).status()).as(id).isEqualTo(entry.getValue());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8827")
    @Test
    @DisplayName("VRF-006: a batch with a record_deliverable of a VERIFIED issue fails as a whole and names the operation")
    void vrf006_batch(Scenario s) {
        SaveResult i = s.verifiedIssue("i");
        State before = state(s, i.id());
        long issues = s.issueCountInProject();
        LedgerException e = Expect.failure(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Save("issue", Fields.of(s.issueFields("new")), Scenario.REASON, null, null),
                        new BatchOpInput.RecordDeliverable("issue", i.id(), "code_change", Scenario.ref('b'),
                                Scenario.REASON, "repo/e2e", "Deliverable summary", null, null, null, null, null))),
                TransitionCode.VERIFIED_ENTITY);
        assertThat(e.details()).containsEntry("op_index", List.of("2"))
                .containsEntry("op", List.of("record_deliverable"));
        assertThat(s.issueCountInProject()).isEqualTo(issues);
        assertThat(state(s, i.id())).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8828")
    @Test
    @DisplayName("VRF-009: the replay of a deliverable that was recorded before the issue was verified returns the stored answer")
    void vrf009_replayComesBeforeTheStateCheck(Scenario s) {
        SaveResult i = s.newIssue("i");
        RecordDeliverableCommand command = deliverable(i.id(), Scenario.ref('a'), null, null, true);
        RecordDeliverableResult first = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, command));
        review(s, Scenario.REVIEWER, "issue", i.id(), 2, "VERIFIED");
        State before = state(s, i.id());
        assertThat(s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, command))).isEqualTo(first);
        assertThat(state(s, i.id())).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8829")
    @Test
    @DisplayName("VRF-012: an issue registrant can verify work done by others, while contributors cannot")
    void vrf012_issueRegistrantCanVerifyOthersWork(Scenario s) {
        String owner = s.actorWith("issue", "verify");
        String recorder = s.actorWith("deliverable", "issue_update", "verify");
        String amender = s.actorWith("deliverable", "verify");
        String observer = s.actorWith("issue", "verify");

        var issueFields = s.issueFields("i");
        issueFields.put("owner_actor_id", owner);
        SaveResult i = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, issueFields));

        s.deliver(recorder, i.id(), Scenario.ref('a'));
        s.bean(RecordDeliverableService.class).recordDeliverable(amender,
                s.withEvidence(amender, deliverable(i.id(), Scenario.ref('a'), "check-1", "passed", null)));
        s.bean(RecordCaseService.class).recordCase(observer,
                new RecordCaseCommand(Scenario.uuid(), i.id(), "seen", Scenario.REASON, null, null, null));

        long version = s.issue(i.id()).version();
        for (String participant : List.of(owner, recorder, amender, observer)) {
            Expect.fails(() -> review(s, participant, "issue", i.id(), version, "VERIFIED"),
                    TransitionCode.SAME_SESSION);
        }
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        assertThat(review(s, Scenario.AUTHOR, "issue", i.id(), version, "VERIFIED").to()).isEqualTo("VERIFIED");
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.VERIFIED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8830")
    @Test
    @DisplayName("VRF-052: spec and task deliverable amenders and owners cannot self-verify")
    void specAndTaskDeliverableAmendersCannotVerify(Scenario s) {
        String owner = s.actorWith("spec", "task", "verify");
        String recorder = s.actorWith("deliverable", "spec_update", "task_update", "verify");
        String amender = s.actorWith("deliverable", "verify");
        String independent = s.actorWith("verify");

        var specFields = s.specFields("sp");
        specFields.put("owner_actor_id", owner);
        SaveResult sp = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, specFields));
        s.bean(RecordDeliverableService.class).recordDeliverable(recorder,
                s.withEvidence(recorder, deliverable("spec", sp.id(), Scenario.ref('s'), null, null, true)));
        s.bean(RecordDeliverableService.class).recordDeliverable(amender,
                s.withEvidence(amender, deliverable("spec", sp.id(), Scenario.ref('s'), "chk-1", "passed", null)));
        long specVer = s.spec(sp.id()).version();
        for (String participant : List.of(Scenario.AUTHOR, owner, recorder, amender)) {
            Expect.fails(() -> review(s, participant, "spec", sp.id(), specVer, "VERIFIED"),
                    TransitionCode.SAME_SESSION);
        }
        assertThat(review(s, independent, "spec", sp.id(), specVer, "VERIFIED").to()).isEqualTo("VERIFIED");

        SaveResult t = s.newTask("t");
        s.bean(RecordDeliverableService.class).recordDeliverable(recorder,
                s.withEvidence(recorder, deliverable("task", t.id(), Scenario.ref('t'), null, null, true)));
        s.bean(RecordDeliverableService.class).recordDeliverable(amender,
                s.withEvidence(amender, deliverable("task", t.id(), Scenario.ref('t'), "chk-2", "passed", null)));
        long taskVer = s.task(t.id()).version();
        for (String participant : List.of(Scenario.AUTHOR, recorder, amender)) {
            Expect.fails(() -> review(s, participant, "task", t.id(), taskVer, "VERIFIED"),
                    TransitionCode.SAME_SESSION);
        }
        assertThat(review(s, independent, "task", t.id(), taskVer, "VERIFIED").to()).isEqualTo("VERIFIED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8831")
    @Test
    @DisplayName("VRF-015: a task is verified by none of the sessions that registered it, own it or completed it at any time")
    void vrf015_taskParticipantsAreRefused(Scenario s) {
        String owner = s.actorWith("task", "verify");
        String first = s.actorWith("task", "verify");
        String second = s.actorWith("task", "verify");
        String independent = s.actorWith("verify");
        var fields = s.taskFields("t");
        fields.put("owner_actor_id", owner);
        SaveResult t = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, fields));
        s.bean(TransitionService.class).transition(first, s.withEvidence(first, s.move("task", t.id(), 1, "COMPLETED", Scenario.EVIDENCE)));
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("task", t.id(), 2, "ACTIVE", null));
        s.bean(TransitionService.class).transition(second, s.withEvidence(second, s.move("task", t.id(), 3, "COMPLETED", Scenario.EVIDENCE)));
        assertThat(s.task(t.id()).version()).isEqualTo(4);
        for (String participant : List.of(Scenario.AUTHOR, owner, first, second)) {
            Expect.fails(() -> review(s, participant, "task", t.id(), 4, "VERIFIED"), TransitionCode.SAME_SESSION);
        }
        assertThat(s.task(t.id()).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(review(s, independent, "task", t.id(), 4, "VERIFIED").to()).isEqualTo("VERIFIED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8832")
    @Test
    @DisplayName("VRF-016: a milestone criterion is judged (MET, NOT_MET) by none of the registrant or completion reporter; leaving MET needs no such check")
    void vrf016_criteriaFollowTheSamePrinciple(Scenario s) {
        String completer = s.actorWith("task", "verify");
        SaveResult c = s.newCriterion("1", "r1", "c1");
        s.bean(TransitionService.class).transition(completer, s.withEvidence(completer, s.move("criterion", c.id(), 1, "COMPLETED",
                Scenario.EVIDENCE)));
        for (String to : List.of("MET", "NOT_MET")) {
            Expect.fails(() -> review(s, Scenario.AUTHOR, "criterion", c.id(), 2, to), TransitionCode.SAME_SESSION);
            Expect.fails(() -> review(s, completer, "criterion", c.id(), 2, to), TransitionCode.SAME_SESSION);
        }
        assertThat(s.bean(Rows.class).criterion(CriterionId.of(c.id())).state()).isEqualTo(CriterionState.COMPLETED);
        String independent = s.actorWith("verify");
        assertThat(review(s, independent, "criterion", c.id(), 2, "MET").to()).isEqualTo("MET");
        Expect.fails(() -> s.bean(ReviewService.class).review(Scenario.AUTHOR,
                s.move("criterion", c.id(), 3, "UNKNOWN", null)), TransitionCode.EVIDENCE_REQUIRED);
        assertThat(s.bean(ReviewService.class).review(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move("criterion", c.id(), 3, "UNKNOWN", Scenario.EVIDENCE))).to()).isEqualTo("UNKNOWN");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8833")
    @Test
    @DisplayName("VRF-018: contributors to merged issues cannot verify the result, while a registrant alone can")
    void vrf018_mergedIssueContributorsCannotVerify(Scenario s) {
        String registrarOfB = s.actorWith("issue", "verify");
        String observerOfB = s.actorWith("issue", "verify");
        String recorderOfA = s.actorWith("deliverable", "issue_update", "verify");
        String recorderOfB = s.actorWith("deliverable", "issue_update", "verify");
        SaveResult a = s.newIssue("a");
        var fieldsOfB = s.issueFields("b");
        SaveResult b = s.bean(SaveService.class).save(registrarOfB, s.create("issue", null, fieldsOfB));
        s.bean(RecordCaseService.class).recordCase(observerOfB,
                new RecordCaseCommand(Scenario.uuid(), b.id(), "seen", Scenario.REASON, null, null, null));
        s.deliver(recorderOfA, a.id(), Scenario.ref('a'));
        s.deliver(recorderOfB, b.id(), Scenario.ref('b'));
        MergeFixture.merge(s, b.id(), s.issue(b.id()).version(), a.id());
        long version = s.issue(a.id()).version();
        for (String refused : List.of(observerOfB, recorderOfA, recorderOfB)) {
            Expect.fails(() -> review(s, refused, "issue", a.id(), version, "VERIFIED"),
                    TransitionCode.SAME_SESSION);
        }
        assertThat(review(s, registrarOfB, "issue", a.id(), version, "VERIFIED").to()).isEqualTo("VERIFIED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8834")
    @Test
    @DisplayName("VRF-019: every record_deliverable saves the target row with its version")
    void vrf019_recordDeliverableAlwaysWritesTheIssue(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        var staleRead = s.issue(i.id());
        assertThat(staleRead.version()).isEqualTo(2);
        RecordDeliverableResult sameOwner = s.deliver(Scenario.AUTHOR, i.id(), Scenario.ref('b'));
        assertThat(sameOwner.version()).isEqualTo(3);
        assertThat(sameOwner.transitionHistoryId()).isNull();
        RecordDeliverableResult checkUpdate = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(i.id(), Scenario.ref('a'), "ci-1", "passed", null)));
        assertThat(checkUpdate.version()).isEqualTo(4);
        assertThat(checkUpdate.transitionHistoryId()).isNull();
        assertThat(s.issue(i.id()).version()).isEqualTo(4);
        var stale = staleRead.transitioned(IssueStatus.VERIFIED, null, java.time.Instant.parse("2026-11-16T00:00:00Z"));
        Expect.fails(() -> s.ctx().tx(() -> ScopedValue.where(ActorScope.CURRENT, AuthorId.OWNER)
                .call(() -> s.bean(Rows.class).saveIssue(stale))), ConflictCode.VERSION_CONFLICT);
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.RESOLVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8835")
    @Test
    @DisplayName("VRF-049: record_deliverable runs no severity code check: an issue with retired severity UNRATED takes deliverables")
    void vrf049_unratedIssueTakesDeliverables(Scenario s) {
        SaveResult open = s.newIssue("open");
        SaveResult resolved = s.resolvedIssue("resolved");
        for (SaveResult i : List.of(open, resolved)) {
            s.ctx().jdbc().sql("UPDATE issue SET severity = 'UNRATED' WHERE id = ?").param(i.id()).update();
        }
        assertThat(s.deliver(Scenario.AUTHOR, open.id(), Scenario.ref('a')).targetState()).isEqualTo("RESOLVED");
        String other = s.actorWith("deliverable", "issue_update");
        assertThat(s.deliver(other, resolved.id(), Scenario.ref('b')).ownerActorId()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.deliver(other, resolved.id(), Scenario.ref('c')).transitionHistoryId()).isNull();
        s.bean(RecordDeliverableService.class).recordDeliverable(other,
                s.withEvidence(other, deliverable(resolved.id(), Scenario.ref('c'), "ci-1", "passed", null)));
        for (SaveResult i : List.of(open, resolved)) {
            assertThat(Objects.requireNonNull(s.issue(i.id()).severity()).value()).isEqualTo("UNRATED");
        }
        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("issue", open.id(), s.issue(open.id()).version(), Map.of("title", "changed"))),
                ValidationCode.CODE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8836")
    @Test
    @DisplayName("VRF-050: a state change runs no severity code check: an issue with retired severity UNRATED is moved, verified and merged")
    void vrf050_unratedIssueChangesState(Scenario s) {
        SaveResult toResolved = s.newIssue("to resolved");
        SaveResult toVerified = s.newIssue("to verified");
        SaveResult notAnIssue = s.newIssue("not an issue");
        SaveResult disputed = s.newIssue("disputed");
        SaveResult merged = s.newIssue("merged");
        SaveResult target = s.newIssue("target");
        for (SaveResult i : List.of(toResolved, toVerified, notAnIssue, disputed, merged)) {
            s.ctx().jdbc().sql("UPDATE issue SET severity = 'UNRATED' WHERE id = ?").param(i.id()).update();
        }
        TransitionService transitions = s.bean(TransitionService.class);
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(toResolved.id(), Scenario.ref('a'), null, null, false)));
        assertThat(transitions.transition(Scenario.AUTHOR,
                s.move("issue", toResolved.id(), s.issue(toResolved.id()).version(), "RESOLVED", null)).to())
                .isEqualTo("RESOLVED");
        assertThat(transitions.transition(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move("issue", notAnIssue.id(), 1, "NOT_AN_ISSUE", Scenario.EVIDENCE))).to())
                .isEqualTo("NOT_AN_ISSUE");
        assertThat(transitions.transition(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move("issue", disputed.id(), 1, "DISPUTED", Scenario.EVIDENCE))).to()).isEqualTo("DISPUTED");
        MergeFixture.merge(s, merged.id(), 1, target.id());
        s.deliver(Scenario.AUTHOR, toVerified.id(), Scenario.ref('b'));
        String independent = s.actorWith("verify");
        assertThat(review(s, independent, "issue", toVerified.id(), s.issue(toVerified.id()).version(), "VERIFIED").to())
                .isEqualTo("VERIFIED");
        for (SaveResult i : List.of(toResolved, toVerified, notAnIssue, disputed, merged)) {
            assertThat(Objects.requireNonNull(s.issue(i.id()).severity()).value()).as(i.id()).isEqualTo("UNRATED");
        }
        assertThat(s.issue(merged.id()).status()).isEqualTo(IssueStatus.MERGED);
        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("issue", notAnIssue.id(), s.issue(notAnIssue.id()).version(), Map.of("title", "changed"))),
                ValidationCode.CODE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8837")
    @RepeatedTest(20)
    @DisplayName("VRF-028: a record_deliverable of the owner and a verification of the same issue at the same time never both succeed")
    void vrf028_deliverableAgainstVerification(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        String independent = s.actorWith("verify");
        List<java.util.concurrent.Callable<Object>> calls = List.of(
                () -> s.deliver(Scenario.AUTHOR, i.id(), Scenario.ref('b')),
                () -> review(s, independent, "issue", i.id(), 2, "VERIFIED"));
        var outcomes = Parallel.all(calls);
        assertThat(outcomes.stream().filter(Parallel.Outcome::succeeded)).hasSizeLessThan(2);
        for (var outcome : outcomes) {
            if (!outcome.succeeded()) {
                assertThat(outcome.failure()).isInstanceOf(LedgerException.class);
                assertThat(((LedgerException) outcome.failure()).code()).isIn(ConflictCode.VERSION_CONFLICT,
                        TransitionCode.TRANSITION_INVALID, TransitionCode.VERIFIED_ENTITY);
            }
        }
        if (outcomes.get(1).succeeded()) {
            assertThat(s.issueDeliverableCount(i.id())).isEqualTo(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8838")
    @Test
    @DisplayName("REM-004: a VERIFIED issue refuses incoming MERGED targets and record_case until a reviewer reopens it")
    void rem004_verifiedIssueRefusesMergeTargetAndRecordCase(Scenario s) {
        SaveResult target = s.resolvedIssue("verified-target");
        String reviewer = s.actorWith("verify");
        assertThat(review(s, reviewer, "issue", target.id(), 2, "VERIFIED").to()).isEqualTo("VERIFIED");

        SaveResult source = s.newIssue("source");
        Expect.fails(() -> MergeFixture.merge(s, source.id(), 1, target.id()), TransitionCode.MERGE_TARGET_INVALID);
        assertThat(s.issue(source.id()).status()).isEqualTo(IssueStatus.OPEN);

        Expect.fails(() -> s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), target.id(), "reopened case after verify",
                        Scenario.REASON, null, null, null)),
                TransitionCode.VERIFIED_ENTITY);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM issue_case WHERE issue_id = ?").param(target.id()).query(Long.class).single()).isZero();

        assertThat(review(s, reviewer, "issue", target.id(), 3, "OPEN").to()).isEqualTo("OPEN");
        assertThat(MergeFixture.merge(s, source.id(), 1, target.id()).to()).isEqualTo("MERGED");
        assertThat(s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), target.id(), "case after reopen",
                        Scenario.REASON, null, null, null)).caseId())
                .isPositive();
    }

    /**
     * The sessions of a test that follows an issue, a spec and a task to their review: one that has a hand in each item and may
     * also verify, the one that records the work, and an independent reviewer.
     */
    private record Parties(String ofIssue, String ofSpec, String ofTask, String recorder, String independent) {

        static Parties create(Scenario s) {
            return new Parties(s.actorWith("issue", "verify"), s.actorWith("spec", "verify"), s.actorWith("task", "verify"),
                    s.actorWith("deliverable", "issue", "spec", "task"), s.actorWith("verify"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8839")
    @Test
    @DisplayName("AUDIT-F1: literal \"owner_actor_id\" in title/summary/purpose does not bypass prior-owner SAME_SESSION blocking")
    void auditF1_literalOwnerActorIdInTextDoesNotBypassPriorOwnerBlocking(Scenario s) {
        Parties parties = Parties.create(s);
        String recorder = parties.recorder();
        String independent = parties.independent();

        var issueFields = s.issueFields("literal \"owner_actor_id\": \"fake\" in title");
        issueFields.put("owner_actor_id", parties.ofIssue());
        SaveResult issue = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, issueFields));
        s.deliver(recorder, issue.id(), Scenario.ref('a'));

        long issueVersion = s.issue(issue.id()).version();
        Expect.fails(() -> review(s, parties.ofIssue(), "issue", issue.id(), issueVersion, "VERIFIED"),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, independent, "issue", issue.id(), issueVersion, "VERIFIED").to()).isEqualTo("VERIFIED");

        SaveResult spec = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null,
                Map.of("project_id", s.projectId(), "title", "spec title",
                        "summary", "text with \"owner_actor_id\": \"fake\"",
                        "owner_actor_id", parties.ofSpec())));
        s.bean(RecordDeliverableService.class).recordDeliverable(recorder,
                s.withEvidence(recorder, deliverable("spec", spec.id(), Scenario.ref('b'), null, null, true)));
        long specVersion = s.spec(spec.id()).version();
        Expect.fails(() -> review(s, parties.ofSpec(), "spec", spec.id(), specVersion, "VERIFIED"),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, independent, "spec", spec.id(), specVersion, "VERIFIED").to()).isEqualTo("VERIFIED");

        SaveResult task = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null,
                Map.of("project_id", s.projectId(), "title", "task title",
                        "purpose", "text with \"owner_actor_id\": \"fake\"",
                        "success_condition", "done",
                        "owner_actor_id", parties.ofTask())));
        s.bean(RecordDeliverableService.class).recordDeliverable(recorder,
                s.withEvidence(recorder, deliverable("task", task.id(), Scenario.ref('c'), null, null, false)));
        s.bean(TransitionService.class).transition(recorder,
                s.withEvidence(recorder, s.move("task", task.id(), s.task(task.id()).version(), "COMPLETED", Scenario.EVIDENCE)));
        long taskVersion = s.task(task.id()).version();
        Expect.fails(() -> review(s, parties.ofTask(), "task", task.id(), taskVersion, "VERIFIED"),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, independent, "task", task.id(), taskVersion, "VERIFIED").to()).isEqualTo("VERIFIED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8840")
    @Test
    @DisplayName("AUDIT-F2: a session that edited a milestone criterion (HistoryOp.EDIT) cannot verify it to MET or NOT_MET")
    void auditF2_criterionEditAuthorCannotSelfVerify(Scenario s) {
        String editor = s.actorWith("task", "verify");
        String independent = s.actorWith("verify");

        SaveResult criterion = s.newCriterion("f2-c1", "m1", "initial criterion text");
        SaveResult edited = s.bean(SaveService.class).save(editor,
                s.edit("criterion", criterion.id(), 1, Map.of("criterion_text", "edited criterion text")));
        assertThat(edited.version()).isEqualTo(2);

        Expect.fails(() -> review(s, editor, "criterion", criterion.id(), 2, "MET"),
                TransitionCode.SAME_SESSION);
        Expect.fails(() -> review(s, editor, "criterion", criterion.id(), 2, "NOT_MET"),
                TransitionCode.SAME_SESSION);
        assertThat(s.criterion(criterion.id()).state()).isEqualTo(CriterionState.UNKNOWN);

        assertThat(review(s, independent, "criterion", criterion.id(), 2, "MET").to()).isEqualTo("MET");
        assertThat(s.criterion(criterion.id()).state()).isEqualTo(CriterionState.MET);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8841")
    @Test
    @DisplayName("HistoryOp.EDIT authors on issue/spec/task and OPEN->RESOLVED transition authors on issue cannot self-verify")
    void r2Blocking1_editAuthorsAndIssueResolveReporterCannotSelfVerify(Scenario s) {
        Parties parties = Parties.create(s);
        String issueResolver = s.actorWith("issue", "verify");
        String recorder = parties.recorder();
        String independent = parties.independent();

        SaveResult issue = s.newIssue("verify-issue");
        s.bean(SaveService.class).save(parties.ofIssue(),
                s.edit("issue", issue.id(), 1, Map.of("title", "edited issue")));
        s.bean(RecordDeliverableService.class).recordDeliverable(recorder,
                s.withEvidence(recorder, deliverable("issue", issue.id(), Scenario.ref('a'), null, null, false)));
        long openVersion = s.issue(issue.id()).version();
        s.bean(TransitionService.class).transition(issueResolver,
                s.move("issue", issue.id(), openVersion, "RESOLVED", null));
        long resolvedVersion = s.issue(issue.id()).version();
        Expect.fails(() -> review(s, parties.ofIssue(), "issue", issue.id(), resolvedVersion, "VERIFIED"),
                TransitionCode.SAME_SESSION);
        Expect.fails(() -> review(s, issueResolver, "issue", issue.id(), resolvedVersion, "VERIFIED"),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, independent, "issue", issue.id(), resolvedVersion, "VERIFIED").to()).isEqualTo("VERIFIED");

        SaveResult spec = s.newSpec("verify-spec");
        s.bean(SaveService.class).save(parties.ofSpec(),
                s.edit("spec", spec.id(), 1, Map.of("acceptance_criteria", "tampered criteria")));
        s.bean(TransitionService.class).transition(recorder,
                s.withEvidence(recorder, s.move("spec", spec.id(), 2, "COMPLETED", Scenario.EVIDENCE)));
        Expect.fails(() -> review(s, parties.ofSpec(), "spec", spec.id(), 3, "VERIFIED"), TransitionCode.SAME_SESSION);
        assertThat(review(s, independent, "spec", spec.id(), 3, "VERIFIED").to()).isEqualTo("VERIFIED");

        SaveResult task = s.newTask("verify-task");
        s.bean(SaveService.class).save(parties.ofTask(),
                s.edit("task", task.id(), 1, Map.of("success_condition", "tampered condition")));
        s.bean(TransitionService.class).transition(recorder,
                s.withEvidence(recorder, s.move("task", task.id(), 2, "COMPLETED", Scenario.EVIDENCE)));
        Expect.fails(() -> review(s, parties.ofTask(), "task", task.id(), 3, "VERIFIED"), TransitionCode.SAME_SESSION);
        assertThat(review(s, independent, "task", task.id(), 3, "VERIFIED").to()).isEqualTo("VERIFIED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8842")
    @Test
    @DisplayName("merging an issue into a target in another project requires issue grant on the target project")
    void mergeAuthorizesTargetProjectUnderLock(Scenario s) {
        String p2 = s.otherProject();
        String p2Author = s.actorWith("issue");
        s.grant(p2Author, p2, "issue");
        String p1Only = s.actorWith("issue");
        s.grant(p1Only, p2, "read");

        SaveResult source = s.newIssue("merge-src");
        var p2Fields = s.issueFields("merge-target");
        p2Fields.put("project_id", p2);
        SaveResult target = s.bean(SaveService.class).save(p2Author, s.create("issue", null, p2Fields));

        Expect.fails(() -> s.bean(TransitionService.class).transition(p1Only,
                s.withEvidence(p1Only, new org.veridger.application.write.TransitionCommand(Scenario.uuid(), "issue", source.id(), 1L,
                        "MERGED", Scenario.REASON, null, null, target.id()))),
                TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.issue(source.id()).status()).isEqualTo(IssueStatus.OPEN);

        assertThat(s.bean(TransitionService.class).transition(p2Author,
                s.withEvidence(p2Author, new org.veridger.application.write.TransitionCommand(Scenario.uuid(), "issue", source.id(), 1L,
                        "MERGED", Scenario.REASON, null, null, target.id()))).to()).isEqualTo("MERGED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8843")
    @Test
    @DisplayName("spec parent must stay in the same project, be acyclic, and block orphaning project moves")
    void specParentSameProjectAcyclicAndProjectMoveGuard(Scenario s) {
        String p2 = s.otherProject();
        String actor = s.actorWith("spec");
        s.grant(actor, p2, "spec");

        SaveResult specA = s.bean(SaveService.class).save(actor, s.create("spec",
                "FREE-A-" + Scenario.uuid().substring(0, 8), Map.of("project_id", s.projectId(), "title", "A")));
        SaveResult specB = s.bean(SaveService.class).save(actor, s.create("spec",
                "FREE-B-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", s.projectId(), "title", "B", "parent_id", specA.id())));
        SaveResult specC = s.bean(SaveService.class).save(actor, s.create("spec",
                "FREE-C-" + Scenario.uuid().substring(0, 8),
                Map.of("project_id", s.projectId(), "title", "C", "parent_id", specB.id())));
        SaveResult otherProjectSpec = s.bean(SaveService.class).save(actor, s.create("spec",
                "FREE-P2-" + Scenario.uuid().substring(0, 8), Map.of("project_id", p2, "title", "P2")));

        // Cross-project parent refused on create and edit
        Expect.refused(() -> s.bean(SaveService.class).save(actor, s.create("spec", null,
                Map.of("project_id", s.projectId(), "title", "bad", "parent_id", otherProjectSpec.id()))), "parent_id",
                ValidationReason.MUST_MATCH, s.projectId());
        Expect.refused(() -> s.bean(SaveService.class).save(actor, s.edit("spec", specA.id(), 1,
                Map.of("parent_id", otherProjectSpec.id()))), "parent_id", ValidationReason.MUST_MATCH, s.projectId());

        // 2-node and 3-node cycles refused
        Expect.refused(() -> s.bean(SaveService.class).save(actor, s.edit("spec", specA.id(), 1,
                Map.of("parent_id", specB.id()))), "parent_id", ValidationReason.MUST_DIFFER_FROM, "id");
        Expect.refused(() -> s.bean(SaveService.class).save(actor, s.edit("spec", specA.id(), 1,
                Map.of("parent_id", specC.id()))), "parent_id", ValidationReason.MUST_DIFFER_FROM, "id");

        // Moving parent spec with children is forbidden; moving child with old parent_id is refused
        Expect.fails(() -> s.bean(SaveService.class).save(actor, s.edit("spec", specA.id(), 1,
                Map.of("project_id", p2))), TransitionCode.PROJECT_MOVE_FORBIDDEN);
        Expect.refused(() -> s.bean(SaveService.class).save(actor, s.edit("spec", specC.id(), 1,
                Map.of("project_id", p2))), "parent_id", ValidationReason.MUST_MATCH, p2);

        // Clearing parent_id while moving succeeds
        SaveResult moved = s.bean(SaveService.class).save(actor, s.edit("spec", specC.id(), 1,
                Map.of("project_id", p2, "parent_id", "")));
        assertThat(moved.version()).isEqualTo(2);
        assertThat(s.spec(specC.id()).projectId().value()).isEqualTo(p2);
        assertThat(s.spec(specC.id()).parentId()).isNull();
    }
}
