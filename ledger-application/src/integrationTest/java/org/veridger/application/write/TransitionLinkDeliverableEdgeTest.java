// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.history.Snapshot;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LinkRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Edge, boundary, and error-path tests for {@link TransitionOperation}, {@link LinkOperation}, and
 * {@link RecordDeliverableOperation}.
 */
@LedgerServiceTest
class TransitionLinkDeliverableEdgeTest {

    @Test
    @DisplayName("Transition validates malformed or missing IDs, unknown target states, evidence sha256, reverse merge order, and merge replay")
    void transitionValidationReverseMergeAndReplay(Scenario s) {
        SaveResult issue1 = s.newIssue("trn-edge-1");
        SaveResult issue2 = s.newIssue("trn-edge-2");
        SaveResult spec = s.newSpec("trn-edge-spec");
        SaveResult task = s.newTask("trn-edge-task");
        SaveResult crit = s.newCriterion("te-1", "M1", "C1");

        TransitionService transitions = s.bean(TransitionService.class);

        // Malformed IDs across all 4 entities
        for (String entity : List.of("issue", "spec", "task", "criterion")) {
            String malformed = "issue".equals(entity) ? "not-an-issue" : "   ";
            Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                    new TransitionCommand(Scenario.uuid(), entity, malformed, 1L, "OPEN", Scenario.REASON, null, null,
                            null)), ValidationCode.VALIDATION_FAILED);
        }

        // Not-found IDs across all 4 entities
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("issue", s.issueId(99), 1, "OPEN", null)), LookupCode.NOT_FOUND);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("spec", s.specId(99), 1, "ACTIVE", null)), LookupCode.NOT_FOUND);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("task", s.taskId(99), 1, "ACTIVE", null)), LookupCode.NOT_FOUND);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("criterion", s.criterionId("99"), 1, "ACTIVE", null)), LookupCode.NOT_FOUND);

        // Unknown target states on spec, task, and criterion
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("spec", spec.id(), 1, "BOGUS", null)), ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("task", task.id(), 1, "BOGUS", null)), ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                s.move("criterion", crit.id(), 1, "BOGUS", null)), ValidationCode.VALIDATION_FAILED);

        // Missing expected_version fails REQUIRED
        ValidationException missingVer = (ValidationException) Expect.failure(() -> transitions.transition(
                Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue", issue1.id(), null, "DISPUTED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(missingVer.issues().getFirst().path()).isEqualTo("expected_version");

        // Blank mergedInto normalizes to null (-> MERGE_TARGET_INVALID); malformed mergedInto fails validation
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue",
                issue1.id(), 1L, "MERGED", Scenario.REASON, null, null, "   ", null)),
                TransitionCode.MERGE_TARGET_INVALID);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue",
                issue1.id(), 1L, "MERGED", Scenario.REASON, null, null, "bad-target", null)),
                ValidationCode.VALIDATION_FAILED);

        // Valid 64-hex evidence_sha256 without uri/attachment fails EVIDENCE_REQUIRED; uri+sha without attachment fails attachment guard; with attachment succeeds
        String sha = "a".repeat(64);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue",
                issue1.id(), 1L, "DISPUTED", Scenario.REASON, null, sha, null, null)),
                TransitionCode.EVIDENCE_REQUIRED);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue",
                issue1.id(), 1L, "DISPUTED", Scenario.REASON, Scenario.EVIDENCE, sha, null, null)),
                ValidationCode.VALIDATION_FAILED);
        TransitionResult disputed = transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(),
                "issue", issue1.id(), 1L, "DISPUTED", Scenario.REASON, Scenario.EVIDENCE, sha, null,
                s.archivedAttachment(Scenario.AUTHOR)));
        assertThat(disputed.to()).isEqualTo("DISPUTED");
        assertThat(Objects.requireNonNull(s.historyRow(disputed.historyId()).evidenceSha256()).hex()).isEqualTo(sha);

        // Reverse merge order (issue2 > issue1) locks target before source, and replay of MERGED uses targetsAnswered
        TransitionCommand reverseMerge = new TransitionCommand(Scenario.uuid(), "issue", issue2.id(), 1L, "MERGED",
                Scenario.REASON, null, null, issue1.id(), null);
        TransitionResult merged = transitions.transition(Scenario.AUTHOR, reverseMerge);
        assertThat(merged.to()).isEqualTo("MERGED");
        assertThat(Objects.requireNonNull(s.issue(issue2.id()).mergedInto()).value()).isEqualTo(issue1.id());
        assertThat(transitions.transition(Scenario.AUTHOR, reverseMerge)).isEqualTo(merged);

        // Replay of a spec review reversal exercises targetsAnswered(reviewReversal=true)
        ReviewService reviews = s.bean(ReviewService.class);
        transitions.transition(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.move("spec", spec.id(), 1, "COMPLETED", Scenario.EVIDENCE)));
        String reviewer = s.actorWith("verify");
        reviews.review(reviewer, s.withEvidence(reviewer, s.move("spec", spec.id(), 2, "ACTIVE", Scenario.EVIDENCE)));
        TransitionCommand reversalCmd = s.withEvidence(reviewer,
                s.move("spec", spec.id(), 3, "VERIFIED", Scenario.EVIDENCE));
        TransitionResult reversed = reviews.review(reviewer, reversalCmd);
        assertThat(reversed.reviewReversal()).isTrue();
        assertThat(reviews.review(reviewer, reversalCmd)).isEqualTo(reversed);
    }

    @Test
    @DisplayName("Link handles null or unknown kinds, duplicate add, absent unlink, multi-link filtering, and latestCreator fallbacks")
    void linkEdgeCasesMultiLinkFilteringAndLatestCreatorFallbacks(Scenario s) {
        SaveResult i1 = s.newIssue("lnk-i1");
        SaveResult i2 = s.newIssue("lnk-i2");
        SaveResult i3 = s.newIssue("lnk-i3");
        SaveResult sp1 = s.newSpec("lnk-sp1");
        SaveResult sp2 = s.newSpec("lnk-sp2");
        SaveResult t1 = s.newTask("lnk-t1");
        SaveResult t2 = s.newTask("lnk-t2");
        SaveResult crit = s.newCriterion("lnk-1", "M1", "C1");

        LinkService links = s.bean(LinkService.class);

        // Null kind fails unknownKind validation
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), null, i1.id(), t1.id(), Scenario.REASON, false)),
                ValidationCode.VALIDATION_FAILED);

        // Unknown relation kind in a batch exercises directionOf orElseThrow
        Expect.fails(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Link("nonexistent_rel", i1.id(), i2.id(), Scenario.REASON, false))),
                ValidationCode.VALIDATION_FAILED);

        // Duplicate link add -> NOTHING_CHANGES across all link kinds
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", i1.id(), t1.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", i1.id(), t2.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_spec", i1.id(), sp1.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "spec_task", sp1.id(), t1.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_task", crit.id(), t1.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_issue", crit.id(), i1.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_spec", crit.id(), sp1.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "blocks", i1.id(), i2.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "blocks", i1.id(), i3.id(), Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "caused_by", i1.id(), i2.id(), Scenario.REASON, false));

        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "issue_task", i1.id(), t1.id(), Scenario.REASON, false)),
                TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "issue_spec", i1.id(), sp1.id(), Scenario.REASON, false)),
                TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "spec_task", sp1.id(), t1.id(), Scenario.REASON, false)),
                TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "criterion_task", crit.id(), t1.id(), Scenario.REASON, false)),
                TransitionCode.NOTHING_CHANGES);

        // Unlink second item when multiple links exist (covers filter non-match + match for issue_task, criterion_link, issue_relation)
        assertThat(links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "issue_task", i1.id(), t2.id(), Scenario.REASON, true)).removed())
                .isTrue();
        assertThat(links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "criterion_spec", crit.id(), sp1.id(), Scenario.REASON, true)).removed())
                .isTrue();
        assertThat(links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "caused_by", i1.id(), i2.id(), Scenario.REASON, true)).removed())
                .isTrue();

        // Unlink absent links -> NOTHING_CHANGES across issue_spec, spec_task, criterion_link
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "issue_spec", i1.id(), sp2.id(), Scenario.REASON, true)),
                TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "spec_task", sp2.id(), t2.id(), Scenario.REASON, true)),
                TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "criterion_spec", crit.id(), sp1.id(), Scenario.REASON, true)),
                TransitionCode.NOTHING_CHANGES);

        // latestCreator in batch when link predates batch (buffered is empty, skips CORRECT row, finds LINK)
        long sp1LinkHistory = Objects.requireNonNull(
                s.history(HistoryEntity.ISSUE_SPEC, i1.id() + "|" + sp1.id()).getFirst().id());
        s.bean(CorrectService.class).correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), sp1LinkHistory, Scenario.REASON));
        BatchResult batchUnlink = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Link("issue_spec", i1.id(), sp1.id(), Scenario.REASON, true)));
        LinkResult unlinkedInBatch = (LinkResult) batchUnlink.results().getFirst();
        assertThat(s.before(unlinkedInBatch.historyId(), Snapshot.IssueSpecRow.class).createdBy())
                .isEqualTo(Scenario.AUTHOR);

        // latestCreator fallback to AuthorId.OWNER when link row exists with no LINK/IMPORT history
        LinkRepository linkRepo = s.bean(LinkRepository.class);
        s.ctx().tx(() -> linkRepo.add(new IssueSpecLink(IssueId.of(i2.id()), SpecId.of(sp2.id()),
                AuthorId.of(Scenario.AUTHOR))));
        LinkResult ownerFallback = links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "issue_spec", i2.id(), sp2.id(), Scenario.REASON, true));
        assertThat(s.before(ownerFallback.historyId(), Snapshot.IssueSpecRow.class).createdBy())
                .isEqualTo(AuthorId.OWNER.value());

        // latestCreator matching HistoryOp.IMPORT row
        s.ctx().tx(() -> linkRepo.add(new SpecTaskLink(SpecId.of(sp2.id()), TaskId.of(t2.id()),
                AuthorId.of(Scenario.REVIEWER))));
        long importId = s.bean(IdAllocator.class).next(Counter.HISTORY);
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op,
                                     changes, reason, operation_key, source_ref)
                VALUES (?, CURRENT_TIMESTAMP, ?, 'ledger_author', 'DECLARED', 'SPEC_TASK', ?, 'IMPORT',
                        '{}', 'imported spec_task link', ?, 'import-test-ref')
                """)
                .param(importId)
                .param(Scenario.REVIEWER)
                .param(sp2.id() + "|" + t2.id())
                .param(Scenario.uuid())
                .update();
        LinkResult importCreator = links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "spec_task", sp2.id(), t2.id(), Scenario.REASON, true));
        assertThat(s.before(importCreator.historyId(), Snapshot.SpecTaskRow.class).createdBy())
                .isEqualTo(Scenario.REVIEWER);
    }

    @Test
    @DisplayName("Deliverable handles soleDeliverable fallback, replay scopes, missing attachment, and completed spec/task owner transitions")
    void deliverableSoleFallbackReplayScopesAndCompletedTargets(Scenario s) {
        SaveResult issue = s.newIssue("dlv-edge-issue");
        SaveResult spec = s.newSpec("dlv-edge-spec");
        SaveResult task = s.newTask("dlv-edge-task");

        RecordDeliverableService deliv = s.bean(RecordDeliverableService.class);
        String ref = Scenario.ref('e');

        // Missing attachment on new deliverable fails across issue, spec, and task
        Expect.fails(() -> deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(),
                "issue", issue.id(), "code_change", ref, Scenario.REASON, "repo/a", "sum", null, null, null, false)),
                ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(),
                "spec", spec.id(), "document", ref, Scenario.REASON, "repo/a", "sum", null, null, null, false)),
                ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(),
                "task", task.id(), "code_change", ref, Scenario.REASON, "repo/a", "sum", null, null, null, false)),
                ValidationCode.VALIDATION_FAILED);

        // Create deliverable with location="repo/a" + blank checkResult/checkedAt; replay after amendment uses DELIVERABLE_ADD
        String creatorOnly = s.actorWith("deliverable_create");
        String updaterOnly = s.actorWith("deliverable_update");
        RecordDeliverableCommand createCmd = s.withEvidence(creatorOnly, new RecordDeliverableCommand(Scenario.uuid(),
                "issue", issue.id(), "code_change", ref, Scenario.REASON, "repo/a", "first", null, "   ", "   ",
                false));
        RecordDeliverableResult created = deliv.recordDeliverable(creatorOnly, createCmd);

        // Amend with location=null (hits soleDeliverable with size==1) and without attachment (allowed on amend)
        RecordDeliverableCommand amendCmd = new RecordDeliverableCommand(Scenario.uuid(), "issue", issue.id(),
                "code_change", ref, Scenario.REASON, null, "first", "chk-1", "passed", null, false);
        RecordDeliverableResult amended = deliv.recordDeliverable(updaterOnly, amendCmd);
        assertThat(amended.deliverableId()).isEqualTo(created.deliverableId());

        // Replay of CREATE still succeeds for creatorOnly (even though deliverable now exists -> targetsAnswered picks DELIVERABLE_ADD)
        assertThat(deliv.recordDeliverable(creatorOnly, createCmd)).isEqualTo(created);
        // Replay of EDIT succeeds for updaterOnly (targetsAnswered picks DELIVERABLE_EDIT) and fails for creatorOnly
        assertThat(deliv.recordDeliverable(updaterOnly, amendCmd)).isEqualTo(amended);
        Expect.fails(() -> deliv.recordDeliverable(creatorOnly, new RecordDeliverableCommand(Scenario.uuid(),
                "issue", issue.id(), "code_change", ref, Scenario.REASON, "repo/a", "first", "chk-2", "passed", null,
                false)), TrustCode.SESSION_NOT_GRANTED);

        // Record second deliverable at "repo/b" with same ref, then record with location=null (soleDeliverable sees size==2 -> inserts 3rd)
        deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "issue", issue.id(), "code_change", ref, Scenario.REASON, "repo/b", "second", null,
                null, null, false)));
        RecordDeliverableResult thirdNullLoc = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordDeliverableCommand(Scenario.uuid(), "issue", issue.id(), "code_change", ref, Scenario.REASON,
                        null, "third-null-loc", null, null, null, false)));
        assertThat(thirdNullLoc.deliverableId()).isNotEqualTo(created.deliverableId());
        assertThat(s.bean(DeliverableRepository.class)
                .findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, issue.id())).hasSize(3);

        // Clear issue owner to null then amend -> covers oldOwner==null && newOwner==null branch
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", issue.id(), s.issue(issue.id()).version(),
                Map.of("owner_actor_id", "")));
        RecordDeliverableResult amendedNoOwner = deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "issue", issue.id(), "code_change", ref, Scenario.REASON, "repo/b", "second",
                "chk-b", "passed", null, false));
        assertThat(amendedNoOwner.ownerActorId()).isNull();
        assertThat(amendedNoOwner.transitionHistoryId()).isNull();

        // Spec: markDone=false keeps PLANNED; markDone=true completes; further deliverables on COMPLETED cover same-owner (op==null) and different-owner (EDIT)
        RecordDeliverableResult specKeepPlanned = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(
                Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "spec", spec.id(), "document",
                        Scenario.ref('1'), Scenario.REASON, "repo/s", "draft", null, null, null, false)));
        assertThat(specKeepPlanned.targetState()).isEqualTo(SpecStatus.PLANNED.name());
        assertThat(s.historyRow(Objects.requireNonNull(specKeepPlanned.transitionHistoryId())).op()).isEqualTo(HistoryOp.EDIT);

        RecordDeliverableResult specComplete = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(
                Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "spec", spec.id(), "document",
                        Scenario.ref('2'), Scenario.REASON, "repo/s", "done", null, null, null, true)));
        assertThat(specComplete.targetState()).isEqualTo(SpecStatus.COMPLETED.name());

        RecordDeliverableResult specSameOwner = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(
                Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "spec", spec.id(), "document",
                        Scenario.ref('3'), Scenario.REASON, "repo/s", "more", null, null, null, true)));
        assertThat(specSameOwner.transitionHistoryId()).isNull();

        RecordDeliverableResult specDiffOwner = deliv.recordDeliverable(Scenario.REVIEWER, s.withEvidence(
                Scenario.REVIEWER, new RecordDeliverableCommand(Scenario.uuid(), "spec", spec.id(), "document",
                        Scenario.ref('4'), Scenario.REASON, "repo/s", "by-rev", null, null, null, true)));
        assertThat(s.historyRow(Objects.requireNonNull(specDiffOwner.transitionHistoryId())).op()).isEqualTo(HistoryOp.EDIT);
        assertThat(specDiffOwner.ownerActorId()).isEqualTo(Scenario.REVIEWER);

        // Task: markDone=false keeps PLANNED; markDone=true completes; further deliverables on COMPLETED cover same-owner and different-owner
        RecordDeliverableResult taskKeepPlanned = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(
                Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "task", task.id(), "code_change",
                        Scenario.ref('5'), Scenario.REASON, "repo/t", "wip", null, null, null, false)));
        assertThat(taskKeepPlanned.targetState()).isEqualTo(TaskState.PLANNED.name());

        RecordDeliverableResult taskComplete = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(
                Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "task", task.id(), "code_change",
                        Scenario.ref('6'), Scenario.REASON, "repo/t", "done", null, null, null, true)));
        assertThat(taskComplete.targetState()).isEqualTo(TaskState.COMPLETED.name());

        RecordDeliverableResult taskSameOwner = deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(
                Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "task", task.id(), "code_change",
                        Scenario.ref('7'), Scenario.REASON, "repo/t", "more", null, null, null, true)));
        assertThat(taskSameOwner.transitionHistoryId()).isNull();

        RecordDeliverableResult taskDiffOwner = deliv.recordDeliverable(Scenario.REVIEWER, s.withEvidence(
                Scenario.REVIEWER, new RecordDeliverableCommand(Scenario.uuid(), "task", task.id(), "code_change",
                        Scenario.ref('8'), Scenario.REASON, "repo/t", "by-rev", null, null, null, true)));
        assertThat(s.historyRow(Objects.requireNonNull(taskDiffOwner.transitionHistoryId())).op()).isEqualTo(HistoryOp.EDIT);
        assertThat(taskDiffOwner.ownerActorId()).isEqualTo(Scenario.REVIEWER);
    }
}
