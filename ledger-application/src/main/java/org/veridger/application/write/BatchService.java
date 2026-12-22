// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.validation.ViolationTranslator;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.BatchOpKind;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes up to 200 author-channel write operations atomically in a single transaction with batch-level and
 * per-operation receipt idempotency.
 *
 * <p>To prevent AB-BA deadlocks with concurrent single writes, grant revocations, and other batches, new batches
 * acquire all entity and {@code session_grant} locks upfront in global canonical order via {@link BatchLockPlanner}
 * and defer {@code ISSUE_CASE} and {@code HISTORY} writes to the end of the transaction via {@link BatchBuffer}.
 */
@Service
@Transactional
public class BatchService {

    private final SaveOperation save;
    private final TransitionOperation transition;
    private final RecordDeliverableOperation recordDeliverable;
    private final RecordCaseOperation recordCase;
    private final LinkOperation link;
    private final CorrectOperation correct;
    private final MilestoneBatchOperation milestone;
    private final RecordVerificationOperation recordVerification;
    private final TestScopeOperation testScope;
    private final TestWaiverOperation testWaiver;
    private final TestTagOperation testTag;
    private final TestCaseSaveOperation testCaseSave;
    private final WriteGate gate;
    private final ReceiptService receipts;
    private final Validator validator;
    private final BatchLockPlanner lockPlanner;
    private final IdAllocator ids;
    private final IssueCaseRepository cases;
    private final HistoryWriter history;

    BatchService(SaveOperation save, TransitionOperation transition,
            RecordDeliverableOperation recordDeliverable, RecordCaseOperation recordCase, LinkOperation link,
            CorrectOperation correct, MilestoneBatchOperation milestone, RecordVerificationOperation recordVerification,
            TestScopeOperation testScope, TestWaiverOperation testWaiver, TestTagOperation testTag,
            TestCaseSaveOperation testCaseSave, WriteGate gate, ReceiptService receipts, Validator validator,
            BatchLockPlanner lockPlanner, IdAllocator ids, IssueCaseRepository cases, HistoryWriter history) {
        this.save = save;
        this.transition = transition;
        this.recordDeliverable = recordDeliverable;
        this.recordCase = recordCase;
        this.link = link;
        this.correct = correct;
        this.milestone = milestone;
        this.recordVerification = recordVerification;
        this.testScope = testScope;
        this.testWaiver = testWaiver;
        this.testTag = testTag;
        this.testCaseSave = testCaseSave;
        this.gate = gate;
        this.receipts = receipts;
        this.validator = validator;
        this.lockPlanner = lockPlanner;
        this.ids = ids;
        this.cases = cases;
        this.history = history;
    }

    public record Recorded(int count) {
    }

    public BatchResult batch(@Nullable String actor, String operationKey, @Nullable List<@Nullable BatchOpInput> ops) {
        AuthorId author = gate.verifyAuthor(actor, operationKey);
        if (ops == null || ops.isEmpty() || ops.size() > BatchOpKind.MAX_OPS_PER_BATCH) {
            throw ValidationException.invalid("ops", ValidationReason.MUST_HOLD_ITEMS, "1",
                    String.valueOf(BatchOpKind.MAX_OPS_PER_BATCH));
        }
        OperationKey batchKey = OperationKey.parse(operationKey);
        List<BatchOpInput> checkedOps = new ArrayList<>(ops.size());
        for (int i = 0; i < ops.size(); i++) {
            BatchOpInput op = ops.get(i);
            if (op == null) {
                throw ValidationException.invalid("ops[" + i + "]", ValidationReason.REQUIRED);
            }
            checkedOps.add(op);
        }
        boolean first = receipts.reserve(batchKey, ReceiptOperation.BATCH, BatchDigest.of(checkedOps), author, Channel.AUTHOR,
                Recorded.class) instanceof ReceiptService.Reservation.Reserved<Recorded>;
        if (!first) {
            List<WriteResult> replayed = new ArrayList<>(checkedOps.size());
            for (int i = 0; i < checkedOps.size(); i++) {
                BatchOpInput op = checkedOps.get(i);
                String opKey = batchKey.derive(i).toString();
                try {
                    requireKeys(op, i);
                    replayed.add(run(author, actor, operationKey, op, opKey, null));
                } catch (LedgerException failure) {
                    throw failure.withDetails(Map.of("op_index", List.of(Integer.toString(i + 1)),
                            "op", List.of(kind(op).token())));
                }
            }
            return new BatchResult(WriteStatus.COMMITTED, replayed.size(), replayed);
        }
        // Validate required keys before acquiring any locks so invalid batches fail fast without locking rows
        for (int i = 0; i < checkedOps.size(); i++) {
            BatchOpInput op = checkedOps.get(i);
            try {
                requireKeys(op, i);
            } catch (LedgerException failure) {
                throw failure.withDetails(Map.of("op_index", List.of(Integer.toString(i + 1)),
                        "op", List.of(kind(op).token())));
            }
        }
        BatchBuffer batch = lockPlanner.acquireLocks(author, checkedOps);
        for (int i = 0; i < checkedOps.size(); i++) {
            BatchOpInput op = checkedOps.get(i);
            String opKey = batchKey.derive(i).toString();
            try {
                run(author, actor, operationKey, op, opKey, batch);
            } catch (LedgerException failure) {
                throw failure.withDetails(Map.of("op_index", List.of(Integer.toString(i + 1)),
                        "op", List.of(kind(op).token())));
            }
        }
        List<WriteResult> results = batch.flush(ids, cases, history, receipts);
        receipts.finish(batchKey, author, new Recorded(results.size()));
        return new BatchResult(WriteStatus.COMMITTED, results.size(), results);
    }

    private void requireKeys(BatchOpInput op, int index) {
        Set<ConstraintViolation<BatchOpInput>> violations = validator.validate(op);
        if (!violations.isEmpty()) {
            throw new ViolationTranslator("ops[" + index + "]").translate(violations);
        }
        if (op instanceof BatchOpInput.Milestone change) {
            MilestoneLinks.from(change);
        }
    }

    private static BatchOpKind kind(BatchOpInput op) {
        return switch (op) {
            case BatchOpInput.Save _ -> BatchOpKind.SAVE;
            case BatchOpInput.Transition _ -> BatchOpKind.TRANSITION;
            case BatchOpInput.RecordDeliverable _ -> BatchOpKind.RECORD_DELIVERABLE;
            case BatchOpInput.RecordCase _ -> BatchOpKind.RECORD_CASE;
            case BatchOpInput.Link _ -> BatchOpKind.LINK;
            case BatchOpInput.Correct _ -> BatchOpKind.CORRECT;
            case BatchOpInput.Milestone _ -> BatchOpKind.MILESTONE;
            case BatchOpInput.RecordVerification _ -> BatchOpKind.RECORD_VERIFICATION;
            case BatchOpInput.TestScope _ -> BatchOpKind.TEST_SCOPE;
            case BatchOpInput.TestWaiver _ -> BatchOpKind.TEST_WAIVER;
            case BatchOpInput.TestTag _ -> BatchOpKind.TEST_TAG;
            case BatchOpInput.TestCaseSave _ -> BatchOpKind.TEST_CASE_SAVE;
        };
    }

    private WriteResult run(AuthorId author, @Nullable String actor, String boundKey, BatchOpInput op, String id,
            @Nullable BatchBuffer batch) {
        return switch (op) {
            case BatchOpInput.Save s -> save.run(actor, boundKey, Channel.AUTHOR,
                    new SaveCommand(id, s.entity(), s.id(), s.expectedVersion(), s.fields(), s.reason(),
                            s.milestone(), s.milestoneId()), batch);
            case BatchOpInput.Transition t -> transition.run(actor, boundKey, Channel.AUTHOR,
                    new TransitionCommand(id, t.entity(), t.id(), t.expectedVersion(), t.to(), t.reason(),
                            t.evidenceUri(), t.evidenceSha256(), t.mergedInto(), t.attachmentId(),
                            t.verificationWaivedReason(), t.testsWaivedReason(), t.rulesWaivedReason()), batch);
            case BatchOpInput.RecordDeliverable d -> recordDeliverable.run(actor, boundKey, Channel.AUTHOR,
                    new RecordDeliverableCommand(id, d.targetEntity(), d.targetId(), d.kind(), d.deliverableRef(),
                            d.reason(), d.location(), d.summary(), d.checkRef(), d.checkResult(), d.checkedAt(),
                            d.markDone(), d.attachmentId(), d.verificationWaivedReason(), d.testsWaivedReason(),
                            d.rulesWaivedReason()), batch);
            case BatchOpInput.RecordCase c -> recordCase.run(actor, boundKey, Channel.AUTHOR,
                    new RecordCaseCommand(id, c.issueId(), c.observation(), c.reason(), c.evidence(),
                            c.sourceQuote(), c.observedAt(), c.attachmentId()), batch);
            case BatchOpInput.Link l -> link.run(actor, boundKey, Channel.AUTHOR,
                    new LinkCommand(id, l.kind(), l.a(), l.b(), l.reason(), l.remove()), batch);
            case BatchOpInput.Correct c -> correct.run(actor, boundKey, Channel.AUTHOR,
                    new CorrectCommand(id, c.historyId(), c.reason(), c.attachmentId()), batch);
            case BatchOpInput.Milestone m -> milestone.run(author, m, OperationKey.parse(id), batch);
            case BatchOpInput.RecordVerification v -> recordVerification.run(actor, boundKey, Channel.AUTHOR,
                    new RecordVerificationCommand(id, v.projectId(), v.targets(), v.methodSummary(), v.items(), v.result(),
                            v.reason(), v.performedAt(), v.environment(), v.attachmentIds()), batch);
            case BatchOpInput.TestScope t -> testScope.run(actor, boundKey, Channel.AUTHOR,
                    new TestScopeCommand(id, t.projectId(), t.entity(), t.id(), t.action(), t.milestoneId(),
                            t.milestone(), t.mode(), t.kind(), t.pattern(), t.selectorNo(), t.reason()), batch);
            case BatchOpInput.TestWaiver w -> testWaiver.run(actor, boundKey, Channel.AUTHOR,
                    new TestWaiverCommand(id, w.projectId(), w.action(), w.milestoneId(), w.milestone(), w.caseId(),
                            w.kind(), w.waiverId(), w.expectedVersion(), w.reason()), batch);
            case BatchOpInput.TestTag t -> testTag.run(actor, boundKey, Channel.AUTHOR,
                    new TestTagCommand(id, t.projectId(), t.action(), t.code(), t.name(), t.expectedVersion(), t.reason()),
                    batch);
            case BatchOpInput.TestCaseSave tc -> testCaseSave.run(actor, boundKey, Channel.AUTHOR,
                    new TestCaseSaveCommand(id, tc.projectId(), tc.id(), tc.expectedVersion(), tc.kind(), tc.title(),
                            tc.purpose(), tc.preconditions(), tc.inputs(), tc.steps(), tc.expectedResult(),
                            tc.postconditions(), tc.environment(), tc.priority(), tc.tags(), tc.state(),
                            tc.milestoneIds(), tc.milestones(), tc.specIds(), tc.reason()), batch);
        };
    }
}
