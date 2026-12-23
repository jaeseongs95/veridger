// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.ItemRef;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.MilestoneResult;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** A milestone and its item links are changed together in the author batch. */
@Component
class MilestoneBatchOperation {

    private final MilestoneService milestones;
    private final WriteGate gate;
    private final Rows rows;
    private final ReceiptService receipts;
    private final HistoryWriter history;

    MilestoneBatchOperation(MilestoneService milestones, WriteGate gate, Rows rows, ReceiptService receipts,
            HistoryWriter history) {
        this.milestones = milestones;
        this.gate = gate;
        this.rows = rows;
        this.receipts = receipts;
        this.history = history;
    }

    MilestoneResult run(AuthorId author, BatchOpInput.Milestone change, OperationKey key, @Nullable BatchBuffer batch) {
        ProjectId project = ProjectId.of(change.projectId());
        MilestoneLinks links = MilestoneLinks.from(change);
        List<Target> targets = links.targets(project, change);
        WriteContext context = new WriteContext(new GateSession(author, Channel.AUTHOR), Reason.of(change.reason()), key,
                batch);
        if (batch == null) {
            targets.forEach(target -> gate.requireLive(author, target));
        } else {
            // the planner pinned the project; the grant comes first, for it does not say whether the project exists
            context.authorize(gate, targets);
            context.pinProject(rows, project);
        }
        return switch (receipts.reserve(key, ReceiptOperation.BATCH, BatchDigest.milestoneReceipt(change), author,
                Channel.AUTHOR, MilestoneResult.class)) {
            case ReceiptService.Reservation.Replayed<MilestoneResult> replayed -> {
                if (batch != null) {
                    batch.recordReplayed(replayed.response());
                }
                yield replayed.response();
            }
            case ReceiptService.Reservation.Reserved<MilestoneResult> _ -> {
                if (batch == null) {
                    throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                            List.of("milestone receipt missing for " + key));
                }
                yield context.session().bind(() -> apply(change, links, context, batch));
            }
        };
    }

    private MilestoneResult apply(BatchOpInput.Milestone change, MilestoneLinks links,
            WriteContext context, BatchBuffer batch) {
        links.items().forEach(item -> requirePinned(item, batch));
        var result = milestones.applyAuthorizedChange(new MilestoneService.Change(change.projectId(),
                change.milestoneId(), change.name(), Boolean.TRUE.equals(change.create()), change.description(),
                MilestoneService.Move.of(change.moveBeforeId(), change.moveAfterId(), change.moveTo()), links.linked(),
                links.unlinked()));
        if (!result.changes().isEmpty()) {
            // one row of the milestone itself: its creation, or the change of its name, description or place
            context.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.MILESTONE, result.id(),
                    result.created() ? HistoryOp.CREATE : HistoryOp.EDIT, result.changes())
                    .withProject(change.projectId()));
        }
        result.linked().forEach(item -> recordLink(context, change.projectId(), item, result, true));
        result.unlinked().forEach(item -> recordLink(context, change.projectId(), item, result, false));
        var response = new MilestoneResult(change.projectId(), result.id(), result.name(), result.created(),
                result.sortOrder(), result.linked().size(), result.unlinked().size(), context.author().value(), context.reason().text());
        batch.recordPendingReceipt(context.operationKey(), context.author(), response);
        return response;
    }

    private static void requirePinned(ItemRef item, BatchBuffer batch) {
        boolean pinned = switch (item.entity()) {
            case ISSUE -> batch.hasPinnedIssue(IssueId.of(item.id()));
            case SPEC -> batch.hasPinnedSpec(SpecId.of(item.id()));
            case TASK -> batch.hasPinnedTask(TaskId.of(item.id()));
            default -> false;
        };
        if (!pinned) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of(item.entity().token(), item.id()));
        }
    }

    private void recordLink(WriteContext context, String projectId, ItemRef item, MilestoneService.Outcome milestone,
            boolean linked) {
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(item.entity(), item.id(), linked ? HistoryOp.LINK : HistoryOp.UNLINK,
                ChangeSet.empty().with("milestone", linked ? null : milestone.name(), linked ? milestone.name() : null))
                .withProject(projectId);
        context.appendHistory(history, linked ? entry.linking(projectId, item.entity(), item.id(), milestone.id())
                : entry.unlinking(projectId, item.entity(), item.id(), milestone.id()));
    }
}
