// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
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
import org.veridger.database.validation.ViolationTranslator;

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
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class BatchService {

    private final BatchOperations operations;
    private final WriteGate gate;
    private final ReceiptService receipts;
    private final Validator validator;
    private final BatchLockPlanner lockPlanner;
    private final IdAllocator ids;
    private final IssueCaseRepository cases;
    private final HistoryWriter history;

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
                inOperation(op, i, () -> {
                    requireKeys(op);
                    replayed.add(operations.run(author, actor, operationKey, op, opKey, null));
                });
            }
            return new BatchResult(WriteStatus.COMMITTED, replayed.size(), replayed);
        }
        // Validate required keys before acquiring any locks so invalid batches fail fast without locking rows
        for (int i = 0; i < checkedOps.size(); i++) {
            BatchOpInput op = checkedOps.get(i);
            inOperation(op, i, () -> requireKeys(op));
        }
        BatchBuffer batch = lockPlanner.acquireLocks(author, checkedOps);
        for (int i = 0; i < checkedOps.size(); i++) {
            BatchOpInput op = checkedOps.get(i);
            String opKey = batchKey.derive(i).toString();
            inOperation(op, i, () -> operations.run(author, actor, operationKey, op, opKey, batch));
        }
        List<WriteResult> results = batch.flush(ids, cases, history, receipts);
        receipts.finish(batchKey, author, new Recorded(results.size()));
        return new BatchResult(WriteStatus.COMMITTED, results.size(), results);
    }

    /**
     * Runs a step of one operation. A failure tells which one it was: by its position from 1 and its kind in the details, and in
     * the paths of a validation error by the place in the request, {@code ops[i]} from 0.
     */
    private static void inOperation(BatchOpInput op, int index, Runnable step) {
        try {
            step.run();
        } catch (LedgerException failure) {
            LedgerException placed = failure instanceof ValidationException invalid
                    ? invalid.below("ops[" + index + "]") : failure;
            throw placed.withDetails(Map.of("op_index", List.of(Integer.toString(index + 1)),
                    "op", List.of(kind(op).token())));
        }
    }

    private void requireKeys(BatchOpInput op) {
        Set<ConstraintViolation<BatchOpInput>> violations = validator.validate(op);
        if (!violations.isEmpty()) {
            throw new ViolationTranslator().translate(violations);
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
            case BatchOpInput.TestTag _ -> BatchOpKind.TEST_TAG;
            case BatchOpInput.TestCaseSave _ -> BatchOpKind.TEST_CASE_SAVE;
        };
    }
}
