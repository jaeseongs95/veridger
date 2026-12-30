// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.write.WriteContext;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.Evidence;
import org.springframework.stereotype.Component;

/**
 * The only writer of history rows, and the only place that turns a replaced row into {@code before_data}. A row is
 * inserted in the transaction of the write, with the milestones it is of; there is no update and no delete anywhere.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class HistoryWriter {

    /** What one history row says; the author, login, time, reason and operation key come from the write context. */
    public record Entry(HistoryEntity entity, String entityId, HistoryOp op, @Nullable String fromState,
            @Nullable String toState, ChangeSet changes, @Nullable Snapshot before, Evidence evidence,
            @Nullable Long correctsId, @Nullable String attachmentId, @Nullable String ownerKey,
            @Nullable String projectId, EntryMilestones milestones) {

        /** The row has the milestones of the record itself; a row of a link, a case, a deliverable or a verification names its records. */
        public static Entry of(HistoryEntity entity, String entityId, HistoryOp op, ChangeSet changes) {
            return new Entry(entity, entityId, op, null, null, changes, null, Evidence.NONE, null, null, null, null,
                    EntryMilestones.of(entity, entityId));
        }

        public Entry withBefore(@Nullable Snapshot snapshot) {
            return new Entry(entity, entityId, op, fromState, toState, changes, snapshot, evidence, correctsId,
                    attachmentId, ownerKey, projectId, milestones);
        }

        public Entry withEvidence(Evidence value) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, value, correctsId,
                    attachmentId, ownerKey, projectId, milestones);
        }

        public Entry withStates(@Nullable String from, @Nullable String to) {
            return new Entry(entity, entityId, op, from, to, changes, before, evidence, correctsId, attachmentId,
                    ownerKey, projectId, milestones);
        }

        public Entry correcting(long historyId) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, historyId,
                    attachmentId, ownerKey, projectId, milestones);
        }

        /** The row points to this attachment (a plain id, no foreign key); the write has checked it, null means none. */
        public Entry withAttachment(@Nullable String id) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId, id,
                    ownerKey, projectId, milestones);
        }

        /**
         * The row belongs to the entity with this id (the issue of a case, the spec of a spec_task link, the target of a
         * deliverable): the write names it from its command and nothing reads it from the key; null means that the row is of
         * an entity itself.
         */
        public Entry withOwner(@Nullable String id) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId,
                    attachmentId, id, projectId, milestones);
        }

        /**
         * The owning project id of the entity this row records, populated directly when already loaded in the write;
         * null when unknown.
         */
        public Entry withProject(@Nullable String projectId) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId,
                    attachmentId, ownerKey, projectId, milestones);
        }

        /**
         * The row has the milestones of these records: the issue of a case, the target of a deliverable, both ends of a link, all
         * targets of a verification.
         * Only the milestones of the project of the row are kept: a milestone belongs to one project.
         */
        public Entry withMilestonesOf(EntryMilestones.Item... items) {
            return withMilestones(EntryMilestones.ofItems(List.of(items)));
        }

        /** The row is of this one milestone, whatever its record is linked to: a run, a test scope, a waiver, a link of a case. */
        public Entry ofMilestone(String milestoneId) {
            return withMilestones(EntryMilestones.ofMilestone(milestoneId));
        }

        /** The row moves something from one milestone to another, so it is of both. */
        public Entry movingBetween(String fromMilestoneId, String toMilestoneId) {
            return withMilestones(EntryMilestones.ofMilestones(List.of(fromMilestoneId, toMilestoneId)));
        }

        /** The write linked the record to the milestone of the project; the row is of that milestone too. */
        public Entry linking(String project, HistoryEntity kind, String id, String milestoneId) {
            return withMilestones(milestones.with(new EntryMilestones.LinkChange(project, new EntryMilestones.Item(kind, id),
                    milestoneId, true)));
        }

        /** The write removed the link of the record to the milestone of the project; the row is of that milestone too. */
        public Entry unlinking(String project, HistoryEntity kind, String id, String milestoneId) {
            return withMilestones(milestones.with(new EntryMilestones.LinkChange(project, new EntryMilestones.Item(kind, id),
                    milestoneId, false)));
        }

        private Entry withMilestones(EntryMilestones value) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId,
                    attachmentId, ownerKey, projectId, value);
        }
    }

    private final HistoryRepository history;
    private final HistoryMilestones milestones;
    private final IdAllocator ids;
    private final LedgerJson json;
    private final Clock clock;

    /** One context/entry pair to persist in a batch flush. */
    public record BatchItem(WriteContext context, Entry entry) {
    }

    /**
     * Holds the numbers of the history, and of the deliverables and cases that a batch numbers before them, until the write ends.
     * A write that renames or moves milestones calls it before it changes them: every history row checks the milestones it is of
     * while its write holds the numbers, so a write that took them after the milestones would wait for one that waits for it.
     * No number is taken, so the history has no gap.
     */
    public void holdNumbers() {
        ids.hold(Counter.DELIVERABLE);
        ids.hold(Counter.ISSUE_CASE);
        ids.hold(Counter.HISTORY);
    }

    /** Appends the row and returns its history id. */
    public long append(WriteContext context, Entry entry) {
        return appendAll(List.of(new BatchItem(context, entry)))[0];
    }

    /**
     * Appends multiple history rows in order, reserving their contiguous ID block in a single {@code id_counter}
     * update+select pair instead of two round-trips per row.
     */
    public long[] appendAll(List<BatchItem> items) {
        if (items.isEmpty()) {
            return new long[0];
        }
        long firstId = ids.reserveRange(Counter.HISTORY, items.size());
        long[] assigned = new long[items.size()];
        List<HistoryEntry> inserted = new ArrayList<>(items.size());
        List<HistoryMilestones.Written> written = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            BatchItem item = items.get(i);
            Instant at = clock.instant();
            assigned[i] = firstId + i;
            inserted.add(row(assigned[i], at, item.context(), item.entry()));
            written.add(new HistoryMilestones.Written(assigned[i], at, item));
        }
        history.insertAll(inserted);
        milestones.append(written);
        return assigned;
    }

    private HistoryEntry row(long id, Instant at, WriteContext context, Entry entry) {
        return new HistoryEntry(id, at, context.author(), context.login(),
                ActorAssurance.DECLARED, entry.entity(), entry.entityId(), entry.op(), entry.fromState(),
                entry.toState(), json.write(entry.changes()),
                entry.before() == null ? null : json.write(entry.before()), context.reason().text(),
                entry.evidence().uri(), entry.evidence().sha256(), entry.correctsId(), context.operationKey(), null,
                entry.attachmentId(), entry.ownerKey(), entry.projectId());
    }
}
