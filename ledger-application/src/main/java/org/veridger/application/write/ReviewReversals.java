// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.veridger.application.history.HistoryKey;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.value.IssueId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Tells whether a reviewer's return of reported work still stands, so that a reviewer may undo it (S-0007). A return
 * stands when the latest transition of the record is a return by the reviewer channel into the state the record is in
 * and nothing but the reviewer channel has written to the record since: no edit, transition or correction of the
 * record, no deliverable and no observation of it. Then no worker has touched the reported result, and an independent
 * reviewer who finds the return was wrong may restore the reported state or verify at once, without the worker
 * reporting the same result again. The rules of the states are not changed: the move out of the working state into
 * {@code VERIFIED} stays refused for every other record.
 */
@Component
class ReviewReversals {

    private final HistoryRepository history;
    private final DeliverableRepository deliverables;
    private final IssueCaseRepository cases;
    private final HistoryQueryRepository historyQueries;

    ReviewReversals(HistoryRepository history, DeliverableRepository deliverables, IssueCaseRepository cases) {
        this(history, deliverables, cases, null);
    }

    @Autowired
    ReviewReversals(HistoryRepository history, DeliverableRepository deliverables, IssueCaseRepository cases,
            HistoryQueryRepository historyQueries) {
        this.history = history;
        this.deliverables = deliverables;
        this.cases = cases;
        this.historyQueries = historyQueries;
    }

    /**
     * Whether a transition row is the undoing of a return: written by the reviewer channel, from the working state to
     * the reported state or to {@code VERIFIED}. Such a row does not make the reviewer one of the people who did the
     * work: the reviewer stays independent of the work it reviews.
     */
    static boolean isReversalRow(HistoryEntry row) {
        return row.op() == HistoryOp.TRANSITION && Objects.equals(Channel.REVIEWER.login(), row.login())
                && LifecycleState.isReviewReversal(row.fromState(), row.toState());
    }

    /**
     * The reported state ({@code RESOLVED} or {@code COMPLETED}) that the standing return left, when the record is in
     * {@code current} because of a return that still stands.
     */
    Optional<String> standingReturn(HistoryEntity entity, String id, LifecycleState current) {
        if (historyQueries == null) {
            return standingReturn(entity, id, current, history.findByEntityAndEntityIdOrderById(entity, id));
        }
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
                .filter(row -> Objects.equals(Channel.REVIEWER.login(), row.login()) && row.sourceRef() == null
                        && LifecycleState.isReviewReturn(row.fromState(), row.toState())
                        && Objects.equals(current.name(), row.toState()))
                .filter(row -> !changedSince(entity, id, row.id(), entries)).map(HistoryEntry::fromState);
    }

    private boolean changedSince(HistoryEntity entity, String id, long returnId, List<HistoryEntry> entries) {
        return entries.stream().anyMatch(row -> after(row, returnId)) || childrenChangedSince(entity, id, returnId);
    }

    private boolean childrenChangedSince(HistoryEntity entity, String id, long returnId) {
        return switch (entity) {
            case ISSUE -> deliverableChangedSince(DeliverableTarget.ISSUE, id, returnId)
                    || caseRecordedSince(id, returnId);
            case SPEC -> deliverableChangedSince(DeliverableTarget.SPEC, id, returnId);
            case TASK -> deliverableChangedSince(DeliverableTarget.TASK, id, returnId);
            default -> false;
        };
    }

    private static boolean after(HistoryEntry row, long returnId) {
        return row.id() > returnId && !Objects.equals(Channel.REVIEWER.login(), row.login());
    }

    private boolean deliverableChangedSince(DeliverableTarget target, String targetId, long returnId) {
        List<Deliverable> rows = deliverables.findByTargetEntityAndTargetIdOrderById(target, targetId);
        if (rows.isEmpty()) {
            return false;
        }
        List<String> keys = rows.stream()
                .map(d -> HistoryKey.deliverableEntityId(target.token(), targetId, d.kind().value(), d.deliverableRef()))
                .toList();
        if (historyQueries != null) {
            return historyQueries.hasChildNonReviewerChangeAfter(HistoryEntity.DELIVERABLE, targetId, keys, returnId,
                    Channel.REVIEWER.login());
        }
        for (String key : keys) {
            if (history.findByEntityAndEntityIdOrderById(HistoryEntity.DELIVERABLE, key).stream()
                    .anyMatch(row -> after(row, returnId))) {
                return true;
            }
        }
        return false;
    }

    private boolean caseRecordedSince(String issueId, long returnId) {
        List<String> keys = cases.findByIssueIdOrderById(IssueId.of(issueId)).stream()
                .map(c -> issueId + "|" + c.id())
                .toList();
        if (keys.isEmpty()) {
            return false;
        }
        if (historyQueries != null) {
            return historyQueries.hasChildNonReviewerChangeAfter(HistoryEntity.ISSUE_CASE, issueId, keys, returnId,
                    Channel.REVIEWER.login());
        }
        return keys.stream().anyMatch(key -> history.findByEntityAndEntityIdOrderById(HistoryEntity.ISSUE_CASE, key)
                .stream().anyMatch(row -> after(row, returnId)));
    }
}
