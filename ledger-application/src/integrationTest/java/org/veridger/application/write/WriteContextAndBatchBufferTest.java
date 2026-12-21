// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.MilestoneResult;
import org.veridger.application.write.WriteResult.RecordCaseResult;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Tests for {@link WriteContext} pin/grant/relation-direction guards and {@link BatchBuffer} deferral,
 * latest-link-author lookup, replay preservation, and surrogate-ID patching on flush.
 */
@LedgerServiceTest
class WriteContextAndBatchBufferTest {

    private static WriteContext context(String actor, BatchBuffer batch) {
        return new WriteContext(new GateSession(AuthorId.of(actor), Channel.AUTHOR), Reason.of(Scenario.REASON),
                OperationKey.parse(Scenario.uuid()), batch);
    }

    @Test
    @DisplayName("Non-batched WriteContext pins entities, checks relation direction, and appends history immediately")
    void nonBatchedWriteContextBehavior(Scenario s) {
        SaveResult issue = s.newIssue("ctx-issue");
        SaveResult spec = s.newSpec("ctx-spec");
        SaveResult task = s.newTask("ctx-task");
        SaveResult crit = s.newCriterion("ctx-1", "M1", "C1");

        Rows rows = s.bean(Rows.class);
        WriteGate gate = s.bean(WriteGate.class);
        CommonCodeRepository codes = s.bean(CommonCodeRepository.class);
        HistoryWriter writer = s.bean(HistoryWriter.class);
        ProjectId project = ProjectId.of(s.projectId());

        WriteContext ctx = new WriteContext(new GateSession(AuthorId.of(Scenario.AUTHOR), Channel.AUTHOR),
                Reason.of(Scenario.REASON), OperationKey.parse(Scenario.uuid()));
        assertThat(ctx.isBatched()).isFalse();
        assertThat(ctx.author()).isEqualTo(AuthorId.of(Scenario.AUTHOR));
        assertThat(ctx.login()).isEqualTo(Channel.AUTHOR.login());

        s.ctx().tx(() -> ctx.session().bind(() -> {
            ctx.pinProject(rows, project);
            ctx.requirePinnedIssue(IssueId.of(issue.id()));
            assertThat(ctx.pinSpec(rows, SpecId.of(spec.id()))).isEqualTo(project);
            assertThat(ctx.pinTask(rows, TaskId.of(task.id()))).isEqualTo(project);
            assertThat(ctx.pinCriterion(rows, CriterionId.of(crit.id()))).isEqualTo(project);

            // markCreated* are safe no-ops outside a batch
            ctx.markCreatedIssue(IssueId.of(issue.id()));
            ctx.markCreatedSpec(SpecId.of(spec.id()));
            ctx.markCreatedTask(TaskId.of(task.id()));
            ctx.markCreatedCriterion(CriterionId.of(crit.id()));

            ctx.authorize(gate, List.of(new Target(project, Scope.ISSUE_UPDATE)));
            ctx.holdRelationDirection(codes, "same_family", CodeDirection.CANONICAL);

            assertThatThrownBy(() -> ctx.holdRelationDirection(codes, "same_family", CodeDirection.GIVEN))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("common_code", "same_family");
                    });

            long historyId = ctx.appendHistory(writer,
                    HistoryWriter.Entry.of(HistoryEntity.ISSUE, issue.id(), HistoryOp.EDIT, ChangeSet.empty()));
            assertThat(historyId).isPositive();
            return Boolean.TRUE;
        }));
    }

    @Test
    @DisplayName("Batched WriteContext rejects unpinned entities, unauthorized targets, and unheld relation directions")
    void batchedWriteContextGuardsAndMarkCreated(Scenario s) {
        SaveResult issue = s.newIssue("batch-ctx-issue");
        SaveResult spec = s.newSpec("batch-ctx-spec");
        SaveResult task = s.newTask("batch-ctx-task");
        SaveResult crit = s.newCriterion("bctx-1", "M1", "C1");

        ProjectId project = ProjectId.of(s.projectId());
        IssueId issueId = IssueId.of(issue.id());
        SpecId specId = SpecId.of(spec.id());
        TaskId taskId = TaskId.of(task.id());
        CriterionId critId = CriterionId.of(crit.id());

        Rows rows = s.bean(Rows.class);
        WriteGate gate = s.bean(WriteGate.class);
        CommonCodeRepository codes = s.bean(CommonCodeRepository.class);
        HistoryWriter writer = s.bean(HistoryWriter.class);

        Target authorizedTarget = new Target(project, Scope.ISSUE_UPDATE);
        Target liveButUnbufferedTarget = new Target(project, Scope.SPEC_UPDATE);
        BatchBuffer emptyBuffer = new BatchBuffer(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(authorizedTarget), Map.of("blocks", CodeDirection.GIVEN));
        WriteContext ctx = context(Scenario.AUTHOR, emptyBuffer);
        assertThat(ctx.isBatched()).isTrue();

        s.ctx().tx(() -> ctx.session().bind(() -> {
            assertThatThrownBy(() -> ctx.pinProject(rows, project))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("project", project.value());
                    });
            assertThatThrownBy(() -> ctx.requirePinnedIssue(issueId))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("issue", issueId.value());
                    });
            assertThatThrownBy(() -> ctx.pinSpec(rows, specId))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("spec", specId.value());
                    });
            assertThatThrownBy(() -> ctx.pinTask(rows, taskId))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("task", taskId.value());
                    });
            assertThatThrownBy(() -> ctx.pinCriterion(rows, critId))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("criterion", critId.value());
                    });

            // markCreated* adds each entity to the pinned set so subsequent pins succeed
            ctx.markCreatedIssue(issueId);
            ctx.markCreatedSpec(specId);
            ctx.markCreatedTask(taskId);
            ctx.markCreatedCriterion(critId);
            ctx.requirePinnedIssue(issueId);
            assertThat(ctx.pinSpec(rows, specId)).isEqualTo(project);
            assertThat(ctx.pinTask(rows, taskId)).isEqualTo(project);
            assertThat(ctx.pinCriterion(rows, critId)).isEqualTo(project);

            // Already authorized target passes
            ctx.authorize(gate, List.of(authorizedTarget));

            // Grant is live in DB for Scenario.AUTHOR, but was not pre-authorized in batch -> CONCURRENT_MODIFICATION
            assertThatThrownBy(() -> ctx.authorize(gate, List.of(liveButUnbufferedTarget)))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("session_grant",
                                project.value() + ":" + Scope.SPEC_UPDATE.token());
                    });

            // Missing grant in DB -> SESSION_NOT_GRANTED via gate.requireLive
            WriteContext nograntCtx = context(Scenario.NOGRANT, emptyBuffer);
            assertThatThrownBy(() -> nograntCtx.authorize(gate, List.of(liveButUnbufferedTarget)))
                    .isInstanceOfSatisfying(TrustException.class,
                            e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

            // Relation direction checks inside batch
            ctx.holdRelationDirection(codes, "blocks", CodeDirection.GIVEN);
            assertThatThrownBy(() -> ctx.holdRelationDirection(codes, "blocks", CodeDirection.CANONICAL))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("common_code", "blocks");
                    });
            assertThatThrownBy(() -> ctx.holdRelationDirection(codes, "same_family", CodeDirection.CANONICAL))
                    .isInstanceOfSatisfying(ConflictException.class, e -> {
                        assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION);
                        assertThat(e.args()).containsExactly("common_code", "same_family");
                    });

            // Batched appendHistory returns negative placeholder slot
            long slot = ctx.appendHistory(writer,
                    HistoryWriter.Entry.of(HistoryEntity.ISSUE, issueId.value(), HistoryOp.EDIT, ChangeSet.empty()));
            assertThat(slot).isNegative();
            return Boolean.TRUE;
        }));

        // Pre-pinned project succeeds inside batch
        BatchBuffer pinnedProjectBuf = new BatchBuffer(Set.of(project), Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Map.of());
        WriteContext pinnedProjectCtx = context(Scenario.AUTHOR, pinnedProjectBuf);
        assertThat(pinnedProjectBuf.hasPinnedProject(project)).isTrue();
        pinnedProjectCtx.pinProject(rows, project);
    }

    @Test
    @DisplayName("BatchBuffer tracks held relation kinds, filters latestLinkAuthor, and flushes all WriteResult variants")
    void batchBufferLatestLinkAuthorAndFlushPatching(Scenario s) {
        SaveResult issue = s.newIssue("buf-issue");
        IssueId issueId = IssueId.of(issue.id());
        ProjectId project = ProjectId.of(s.projectId());
        Instant now = s.ctx().clock().instant();

        BatchBuffer buffer = new BatchBuffer(Set.of(project), Set.of(issueId), Set.of(), Set.of(), Set.of(),
                Set.of(new Target(project, Scope.ISSUE_UPDATE)), Map.of("blocks", CodeDirection.GIVEN));
        assertThat(buffer.hasHeldRelationKind("blocks", CodeDirection.GIVEN)).isTrue();
        assertThat(buffer.hasHeldRelationKind("blocks", CodeDirection.CANONICAL)).isFalse();
        assertThat(buffer.hasHeldRelationKind("same_family", CodeDirection.CANONICAL)).isFalse();
        assertThat(buffer.isAuthorized(new Target(project, Scope.ISSUE_UPDATE))).isTrue();
        assertThat(buffer.isAuthorized(new Target(project, Scope.SPEC_UPDATE))).isFalse();

        WriteContext firstAuthor = context(Scenario.AUTHOR, buffer);
        WriteContext secondAuthor = context(Scenario.ISSUE_ONLY, buffer);

        // Empty buffer -> empty latestLinkAuthor
        assertThat(buffer.latestLinkAuthor(HistoryEntity.ISSUE_SPEC, "I|S")).isEmpty();

        // Defer a case (entry is null until flush), a LINK on another entity, wrong entityId, matching LINK, and UNLINK
        BatchBuffer.DeferredCase deferredCase = buffer.deferCase(firstAuthor, issueId, "buffered obs", "ev", "quote",
                now, null, ChangeSet.empty(), now);
        assertThat(buffer.latestLinkAuthor(HistoryEntity.ISSUE_SPEC, "I|S")).isEmpty();

        long h1 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.SPEC_TASK, "I|S", HistoryOp.LINK, ChangeSet.empty()));
        long h2 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.ISSUE_SPEC, "OTHER|S", HistoryOp.LINK, ChangeSet.empty()));
        long h3 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.ISSUE_SPEC, "I|S", HistoryOp.LINK, ChangeSet.empty()));
        long h4 = buffer.deferHistory(secondAuthor,
                HistoryWriter.Entry.of(HistoryEntity.ISSUE_SPEC, "I|S", HistoryOp.LINK, ChangeSet.empty()));
        long h5 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.ISSUE_SPEC, "I|S", HistoryOp.UNLINK, ChangeSet.empty()));
        long h6 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.ISSUE, issue.id(), HistoryOp.TRANSITION, ChangeSet.empty())
                        .withStates("OPEN", "DISPUTED"));
        long h7 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.DELIVERABLE, issue.id() + "@ref", HistoryOp.CREATE,
                        ChangeSet.empty()).withOwner(issue.id()));
        long h8 = buffer.deferHistory(firstAuthor,
                HistoryWriter.Entry.of(HistoryEntity.ISSUE, issue.id(), HistoryOp.CORRECT, ChangeSet.empty())
                        .correcting(issue.historyId()));

        // Latest LINK author ignores UNLINK, wrong entity, wrong entityId, and null-entry case slot
        assertThat(buffer.latestLinkAuthor(HistoryEntity.ISSUE_SPEC, "I|S"))
                .contains(AuthorId.of(Scenario.ISSUE_ONLY));

        IdAllocator ids = s.bean(IdAllocator.class);
        IssueCaseRepository cases = s.bean(IssueCaseRepository.class);
        HistoryWriter historyWriter = s.bean(HistoryWriter.class);
        ReceiptService receipts = s.bean(ReceiptService.class);

        AuthorId author = AuthorId.of(Scenario.AUTHOR);
        List<WriteResult> flushed = s.ctx().tx(() -> firstAuthor.session().bind(() -> {
            OperationKey kSave = reserveReceipt(receipts, author, ReceiptOperation.SAVE, SaveResult.class);
            OperationKey kTrans = reserveReceipt(receipts, author, ReceiptOperation.TRANSITION, TransitionResult.class);
            OperationKey kDelivNull = reserveReceipt(receipts, author, ReceiptOperation.RECORD_DELIVERABLE,
                    RecordDeliverableResult.class);
            OperationKey kDelivSlot = reserveReceipt(receipts, author, ReceiptOperation.RECORD_DELIVERABLE,
                    RecordDeliverableResult.class);
            OperationKey kCase = reserveReceipt(receipts, author, ReceiptOperation.RECORD_CASE, RecordCaseResult.class);
            OperationKey kLink = reserveReceipt(receipts, author, ReceiptOperation.LINK, LinkResult.class);
            OperationKey kCorrect = reserveReceipt(receipts, author, ReceiptOperation.CORRECT, CorrectResult.class);
            OperationKey kVersion = reserveReceipt(receipts, author, ReceiptOperation.BATCH,
                    MilestoneResult.class);

            SaveResult replayedSave = new SaveResult(WriteStatus.COMMITTED, "issue", issue.id(), 1L,
                    issue.historyId(), Scenario.AUTHOR, Channel.AUTHOR.login());
            buffer.recordReplayed(replayedSave);
            buffer.recordPendingReceipt(kSave, author, new SaveResult(WriteStatus.COMMITTED, "issue", issue.id(),
                    2L, h1, Scenario.AUTHOR, Channel.AUTHOR.login()));
            buffer.recordPendingReceipt(kTrans, author, new TransitionResult(WriteStatus.COMMITTED, "issue",
                    issue.id(), "OPEN", "DISPUTED", 2L, h6, Scenario.AUTHOR, Channel.AUTHOR.login(), null, null));
            buffer.recordPendingReceipt(kDelivNull, author, new RecordDeliverableResult(WriteStatus.COMMITTED, "issue",
                    issue.id(), 10L, "OPEN", Scenario.AUTHOR, 2L, h7, null, Scenario.AUTHOR, Channel.AUTHOR.login()));
            buffer.recordPendingReceipt(kDelivSlot, author, new RecordDeliverableResult(WriteStatus.COMMITTED, "issue",
                    issue.id(), 11L, "RESOLVED", Scenario.AUTHOR, 3L, h2, h6, Scenario.AUTHOR, Channel.AUTHOR.login()));
            buffer.recordPendingReceipt(kCase, author, new RecordCaseResult(WriteStatus.COMMITTED, "issue_case",
                    issue.id() + "|" + deferredCase.caseSlot(), deferredCase.caseSlot(), issue.id(),
                    deferredCase.historySlot(), Scenario.AUTHOR, Channel.AUTHOR.login()));
            buffer.recordPendingReceipt(kLink, author, new LinkResult(WriteStatus.COMMITTED, "issue_spec", "I|S",
                    true, h5, Scenario.AUTHOR, Channel.AUTHOR.login()));
            buffer.recordPendingReceipt(kCorrect, author, new CorrectResult(WriteStatus.COMMITTED, issue.historyId(),
                    h8, Scenario.AUTHOR, Channel.AUTHOR.login()));
            buffer.recordPendingReceipt(kVersion, author, new MilestoneResult(s.projectId(), "v-1", "1.0.0",
                    true, 1L, 0, 0, Scenario.AUTHOR, Scenario.REASON));
            // Positive non-placeholder historyId passed directly through resolve()
            OperationKey kPositive = reserveReceipt(receipts, author, ReceiptOperation.SAVE, SaveResult.class);
            buffer.recordPendingReceipt(kPositive, author, new SaveResult(WriteStatus.COMMITTED, "issue", issue.id(),
                    3L, issue.historyId(), Scenario.AUTHOR, Channel.AUTHOR.login()));

            // Also touch h3, h4 so every deferred slot is persisted cleanly
            assertThat(h3).isNegative();
            assertThat(h4).isNegative();
            return buffer.flush(ids, cases, historyWriter, receipts);
        }));

        assertThat(flushed).hasSize(10);
        assertThat(flushed.get(0)).isInstanceOfSatisfying(SaveResult.class,
                r -> assertThat(r.historyId()).isEqualTo(issue.historyId()));
        assertThat(flushed.get(1)).isInstanceOfSatisfying(SaveResult.class,
                r -> assertThat(r.historyId()).isPositive());
        assertThat(flushed.get(2)).isInstanceOfSatisfying(TransitionResult.class,
                r -> assertThat(r.historyId()).isPositive());
        assertThat(flushed.get(3)).isInstanceOfSatisfying(RecordDeliverableResult.class, r -> {
            assertThat(r.historyId()).isPositive();
            assertThat(r.transitionHistoryId()).isNull();
        });
        assertThat(flushed.get(4)).isInstanceOfSatisfying(RecordDeliverableResult.class, r -> {
            assertThat(r.historyId()).isPositive();
            assertThat(r.transitionHistoryId()).isPositive();
        });
        assertThat(flushed.get(5)).isInstanceOfSatisfying(RecordCaseResult.class, r -> {
            assertThat(r.caseId()).isPositive();
            assertThat(r.id()).isEqualTo(issue.id() + "|" + r.caseId());
            assertThat(r.historyId()).isPositive();
        });
        assertThat(flushed.get(6)).isInstanceOfSatisfying(LinkResult.class,
                r -> assertThat(r.historyId()).isPositive());
        assertThat(flushed.get(7)).isInstanceOfSatisfying(CorrectResult.class,
                r -> assertThat(r.historyId()).isPositive());
        assertThat(flushed.get(8)).isInstanceOfSatisfying(MilestoneResult.class,
                r -> assertThat(r.name()).isEqualTo("1.0.0"));
        assertThat(flushed.get(9)).isInstanceOfSatisfying(SaveResult.class,
                r -> assertThat(r.historyId()).isEqualTo(issue.historyId()));
    }

    @Test
    @DisplayName("A new batch containing an already-answered derived operation key replays that op and flushes remaining ops")
    void batchReplaysPreExecutedDerivedOpEndToEnd(Scenario s) {
        String batchId = Scenario.uuid();
        OperationKey batchKey = OperationKey.parse(batchId);
        Map<String, String> firstFields = s.issueFields("pre-executed-first");
        SaveResult singleFirst = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(
                batchKey.derive(0).toString(), "issue", null, 0L, Fields.of(firstFields), Scenario.REASON));

        BatchResult result = s.bean(BatchService.class).batch(Scenario.AUTHOR, batchId, List.of(
                new BatchOpInput.Save("issue", Fields.of(firstFields), Scenario.REASON, null, 0L),
                new BatchOpInput.Save("issue", Fields.of(s.issueFields("second-in-batch")), Scenario.REASON, null, 0L)));

        assertThat(result.count()).isEqualTo(2);
        assertThat(result.results().get(0)).isEqualTo(singleFirst);
        assertThat(result.results().get(1)).isInstanceOfSatisfying(SaveResult.class, second -> {
            assertThat(second.id()).isNotEqualTo(singleFirst.id());
            assertThat(second.historyId()).isPositive();
        });
        Expect.fails(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, batchId, List.of(
                new BatchOpInput.Save("issue", Fields.of(firstFields), Scenario.REASON, null, 0L))),
                ConflictCode.OPERATION_CONFLICT);
    }

    @Test
    @DisplayName("BatchBuffer latestRecordedVerification honors operation order and skips verifications retracted in the same batch")
    void batchBufferLatestRecordedVerificationSkipsRetracted(Scenario s) {
        ProjectId project = ProjectId.of(s.projectId());
        BatchBuffer buffer = new BatchBuffer(Set.of(project), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Map.of());
        WriteContext batched = context(Scenario.AUTHOR, buffer);
        WriteContext unbatched = new WriteContext(new GateSession(AuthorId.of(Scenario.AUTHOR), Channel.AUTHOR),
                Reason.of(Scenario.REASON), OperationKey.parse(Scenario.uuid()));

        assertThat(unbatched.retractedVerifications()).isEmpty();
        assertThat(unbatched.latestBatchVerification(DeliverableTarget.TASK, "T-1")).isEmpty();
        unbatched.markRecordedVerification("V-0", VerificationVerdict.PASS, 0L,
                List.of(new VerificationRepository.Target(DeliverableTarget.TASK, "T-1")), List.of());
        assertThat(unbatched.latestBatchVerification(DeliverableTarget.TASK, "T-1")).isEmpty();

        assertThat(batched.retractedVerifications()).isEmpty();
        assertThat(batched.latestBatchVerification(DeliverableTarget.TASK, "T-1")).isEmpty();

        batched.markRecordedVerification("V-1", VerificationVerdict.PASS, 1L,
                List.of(new VerificationRepository.Target(DeliverableTarget.TASK, "T-1")), List.of());
        batched.markRecordedVerification("V-2", VerificationVerdict.FAIL, 2L,
                List.of(new VerificationRepository.Target(DeliverableTarget.TASK, "T-1")), List.of());
        assertThat(batched.latestBatchVerification(DeliverableTarget.TASK, "T-1"))
                .contains(new VerificationRepository.Latest("V-2", VerificationVerdict.FAIL, 2L));
        assertThat(batched.latestBatchVerification(DeliverableTarget.ISSUE, "T-1")).isEmpty();
        assertThat(batched.latestBatchVerification(DeliverableTarget.TASK, "T-OTHER")).isEmpty();

        assertThat(buffer.claimRetraction("V-2")).isTrue();
        assertThat(batched.retractedVerifications()).containsExactly("V-2");
        assertThat(batched.latestBatchVerification(DeliverableTarget.TASK, "T-1"))
                .contains(new VerificationRepository.Latest("V-1", VerificationVerdict.PASS, 1L));

        assertThat(buffer.claimRetraction("V-1")).isTrue();
        assertThat(batched.latestBatchVerification(DeliverableTarget.TASK, "T-1")).isEmpty();
    }

    private static <R> OperationKey reserveReceipt(ReceiptService receipts, AuthorId author, ReceiptOperation op,
            Class<R> type) {
        OperationKey key = OperationKey.parse(Scenario.uuid());
        receipts.reserve(key, op, CanonicalPayload.digest(op.name(), CanonicalPayload.Fields.empty().text("k", key.toString())),
                author, Channel.AUTHOR, type);
        return key;
    }
}
