// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.HistoryKey;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.InLists;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.value.IssueId;

/**
 * Tells whether a reviewer's return of reported work still stands, so that a reviewer may undo it. A return
 * stands when the latest transition of the record is a return by the reviewer channel into the state the record is in
 * and nothing but the reviewer channel has written to the record since: no edit, transition or correction of the
 * record, no deliverable and no observation of it. Then no worker has touched the reported result, and an independent
 * reviewer who finds the return was wrong may restore the reported state or verify at once, without the worker
 * reporting the same result again. The rules of the states are not changed: the move out of the working state into
 * {@code VERIFIED} stays refused for every other record.
 */
@Component
@RequiredArgsConstructor
class ReviewReversals {

    private final DeliverableRepository deliverables;
    private final IssueCaseRepository cases;
    private final HistoryQueryRepository historyQueries;
    private final HistoryRepository historyRows;
    private final VerificationRepository verifications;

    /**
     * The rows of a record that are steps of the work, without those that undid a return that stood. The reviewer who undoes a
     * return did not do the work and stays independent of it. The same move without a return to undo is a report of finished
     * work, also when it came through the reviewer channel, so it stays among the rows and its session is one of the work.
     *
     * @param entries the whole history of the record, oldest first
     */
    List<HistoryEntry> workRows(HistoryEntity entity, String id, List<HistoryEntry> entries) {
        Map<Long, Long> undone = undoneReturns(entity, id, entries);
        return entries.stream().filter(row -> !undone.containsKey(row.id())).toList();
    }

    /**
     * The last return of reported work by a reviewer that no reviewer undid: what was checked before it does not count for the next
     * completion. A return that was undone found nothing wrong with the work, so the checks before it still count.
     */
    Optional<HistoryEntry> lastReturn(HistoryEntity entity, String id) {
        if (verifications.lastReturn(DeliverableTarget.of(entity), id).isEmpty()) {
            return Optional.empty();
        }
        return standingOf(entity, id, historyRows.findByEntityAndEntityIdOrderById(entity, id));
    }

    /** The last return among the history of a record, oldest first, that no reviewer undid. */
    private Optional<HistoryEntry> standingOf(HistoryEntity entity, String id, List<HistoryEntry> entries) {
        Map<Long, Long> undone = undoneReturns(entity, id, entries);
        return entries.reversed().stream()
                .filter(row -> row.op() == HistoryOp.TRANSITION && isReturnInto(row, row.toState())
                        && !undone.containsValue(row.id()))
                .findFirst();
    }

    /**
     * As {@link #lastReturn} for several records: only those that a reviewer ever returned have their history read, all with
     * one statement per part of the list.
     */
    Map<String, HistoryEntry> lastReturns(HistoryEntity entity, Collection<String> ids) {
        Map<String, HistoryEntry> out = new HashMap<>();
        Collection<String> returned = verifications.returnedAmong(DeliverableTarget.of(entity), ids);
        if (returned.isEmpty()) {
            return out;
        }
        InLists.read(returned, chunk -> historyRows.findByEntityAndEntityIdInOrderById(entity, chunk)).stream()
                .collect(Collectors.groupingBy(HistoryEntry::entityId))
                .forEach((id, entries) -> standingOf(entity, id, entries).ifPresent(row -> out.put(id, row)));
        return out;
    }

    /** The returns that a reviewer undid while they stood: the id of the move that undid each, and the id of the return. */
    private Map<Long, Long> undoneReturns(HistoryEntity entity, String id, List<HistoryEntry> entries) {
        Map<Long, Long> undone = new HashMap<>();
        HistoryEntry previousMove = null;
        boolean changedSinceMove = false;
        for (HistoryEntry row : entries) {
            if (row.op() != HistoryOp.TRANSITION) {
                changedSinceMove |= !Objects.equals(Channel.REVIEWER.login(), row.login());
                continue;
            }
            if (previousMove != null && !changedSinceMove && undoes(entity, id, row, previousMove)) {
                undone.put(Objects.requireNonNull(row.id()), Objects.requireNonNull(previousMove.id()));
            }
            previousMove = row;
            changedSinceMove = false;
        }
        return undone;
    }

    /** Whether the move undid the return {@code previous}, and no deliverable or observation came between the two. */
    private boolean undoes(HistoryEntity entity, String id, HistoryEntry row, HistoryEntry previous) {
        return Objects.equals(Channel.REVIEWER.login(), row.login())
                && LifecycleState.isReviewReversal(row.fromState(), row.toState())
                && isReturnInto(previous, row.fromState())
                && !childrenChangedBetween(entity, id, Objects.requireNonNull(previous.id()), Objects.requireNonNull(row.id()));
    }

    private static boolean isReturnInto(HistoryEntry row, @Nullable String state) {
        return Objects.equals(Channel.REVIEWER.login(), row.login()) && row.sourceRef() == null
                && LifecycleState.isReviewReturn(row.fromState(), row.toState()) && Objects.equals(state, row.toState());
    }

    /**
     * The reported state ({@code RESOLVED} or {@code COMPLETED}) that the standing return left, when the record is in
     * {@code current} because of a return that still stands.
     */
    Optional<String> standingReturn(HistoryEntity entity, String id, LifecycleState current) {
        return historyQueries.latestTransition(entity, id)
                .filter(t -> Objects.equals(Channel.REVIEWER.login(), t.login()) && t.sourceRef() == null
                        && LifecycleState.isReviewReturn(t.fromState(), t.toState())
                        && Objects.equals(current.name(), t.toState()))
                .filter(t -> !historyQueries.hasNonReviewerChangeAfter(entity, id, t.id(), Channel.REVIEWER.login())
                        && !childrenChangedSince(entity, id, t.id()))
                .map(HistoryQueryRepository.TransitionMeta::fromState);
    }

    /** As {@link #standingReturn(HistoryEntity, String, LifecycleState)}, with the history of the record already read. */
    Optional<String> standingReturn(HistoryEntity entity, String id, LifecycleState current,
            List<HistoryEntry> entries) {
        return entries.reversed().stream().filter(row -> row.op() == HistoryOp.TRANSITION).findFirst()
                .filter(row -> isReturnInto(row, current.name()))
                .filter(row -> !changedSince(entity, id, Objects.requireNonNull(row.id()), entries))
                .map(HistoryEntry::fromState);
    }

    private boolean changedSince(HistoryEntity entity, String id, long returnId, List<HistoryEntry> entries) {
        return entries.stream().anyMatch(row -> after(row, returnId)) || childrenChangedSince(entity, id, returnId);
    }

    private boolean childrenChangedSince(HistoryEntity entity, String id, long returnId) {
        return childrenChangedBetween(entity, id, returnId, null);
    }

    private boolean childrenChangedBetween(HistoryEntity entity, String id, long returnId, @Nullable Long beforeId) {
        return switch (entity) {
            case ISSUE -> deliverableChangedBetween(DeliverableTarget.ISSUE, id, returnId, beforeId)
                    || caseRecordedBetween(id, returnId, beforeId);
            case SPEC -> deliverableChangedBetween(DeliverableTarget.SPEC, id, returnId, beforeId);
            case TASK -> deliverableChangedBetween(DeliverableTarget.TASK, id, returnId, beforeId);
            default -> false;
        };
    }

    private static boolean after(HistoryEntry row, long returnId) {
        return Objects.requireNonNull(row.id()) > returnId && !Objects.equals(Channel.REVIEWER.login(), row.login());
    }

    private boolean deliverableChangedBetween(DeliverableTarget target, String targetId, long returnId, @Nullable Long beforeId) {
        List<Deliverable> rows = deliverables.findByTargetEntityAndTargetIdOrderById(target, targetId);
        if (rows.isEmpty()) {
            return false;
        }
        List<String> keys = rows.stream()
                .map(d -> HistoryKey.deliverableEntityId(target.token(), targetId, d.kind().value(), d.deliverableRef()))
                .toList();
        return historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.DELIVERABLE, targetId, keys, returnId, beforeId,
                Channel.REVIEWER.login());
    }

    private boolean caseRecordedBetween(String issueId, long returnId, @Nullable Long beforeId) {
        List<String> keys = cases.findByIssueIdOrderById(IssueId.of(issueId)).stream()
                .map(c -> HistoryKey.caseEntityId(issueId, c.id()))
                .toList();
        if (keys.isEmpty()) {
            return false;
        }
        return historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.ISSUE_CASE, issueId, keys, returnId, beforeId,
                Channel.REVIEWER.login());
    }
}
