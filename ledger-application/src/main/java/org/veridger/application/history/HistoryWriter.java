// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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
 * inserted in the transaction of the write; there is no update and no delete anywhere.
 */
@Component
public class HistoryWriter {

    /** What one history row says; the author, login, time, reason and operation key come from the write context. */
    public record Entry(HistoryEntity entity, String entityId, HistoryOp op, @Nullable String fromState,
            @Nullable String toState, ChangeSet changes, @Nullable Snapshot before, Evidence evidence,
            @Nullable Long correctsId, @Nullable String attachmentId, @Nullable String ownerKey,
            @Nullable String projectId) {

        public static Entry of(HistoryEntity entity, String entityId, HistoryOp op, ChangeSet changes) {
            return new Entry(entity, entityId, op, null, null, changes, null, Evidence.NONE, null, null, null, null);
        }

        public Entry withBefore(@Nullable Snapshot snapshot) {
            return new Entry(entity, entityId, op, fromState, toState, changes, snapshot, evidence, correctsId,
                    attachmentId, ownerKey, projectId);
        }

        public Entry withEvidence(Evidence value) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, value, correctsId,
                    attachmentId, ownerKey, projectId);
        }

        public Entry withStates(@Nullable String from, @Nullable String to) {
            return new Entry(entity, entityId, op, from, to, changes, before, evidence, correctsId, attachmentId,
                    ownerKey, projectId);
        }

        public Entry correcting(long historyId) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, historyId,
                    attachmentId, ownerKey, projectId);
        }

        /** The row points to this attachment (a plain id, no foreign key); the write has checked it, null means none. */
        public Entry withAttachment(@Nullable String id) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId, id,
                    ownerKey, projectId);
        }

        /**
         * The row belongs to the entity with this id (the issue of a case, the spec of a spec_task link, the target of a
         * deliverable): the write names it from its command and nothing reads it from the key; null means that the row is of
         * an entity itself.
         */
        public Entry withOwner(@Nullable String id) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId,
                    attachmentId, id, projectId);
        }

        /**
         * The owning project id of the entity this row records, populated directly when already loaded in the write;
         * null when unknown.
         */
        public Entry withProject(@Nullable String projectId) {
            return new Entry(entity, entityId, op, fromState, toState, changes, before, evidence, correctsId,
                    attachmentId, ownerKey, projectId);
        }
    }

    private final HistoryRepository history;
    private final IdAllocator ids;
    private final LedgerJson json;
    private final Clock clock;

    public HistoryWriter(HistoryRepository history, IdAllocator ids, LedgerJson json, Clock clock) {
        this.history = history;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    /** One context/entry pair to persist in a batch flush. */
    public record BatchItem(WriteContext context, Entry entry) {
    }

    /** Appends the row and returns its history id. */
    public long append(WriteContext context, Entry entry) {
        long id = ids.next(Counter.HISTORY);
        return insertRow(id, clock.instant(), context, entry);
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
        for (int i = 0; i < items.size(); i++) {
            BatchItem item = items.get(i);
            assigned[i] = insertRow(firstId + i, clock.instant(), item.context(), item.entry());
        }
        return assigned;
    }

    private long insertRow(long id, Instant at, WriteContext context, Entry entry) {
        HistoryEntry row = new HistoryEntry(id, at, context.author(), context.login(),
                ActorAssurance.DECLARED, entry.entity(), entry.entityId(), entry.op(), entry.fromState(),
                entry.toState(), json.write(entry.changes()),
                entry.before() == null ? null : json.write(entry.before()), context.reason().text(),
                entry.evidence().uri(), entry.evidence().sha256(), entry.correctsId(), context.operationKey(), null,
                entry.attachmentId(), entry.ownerKey(), entry.projectId());
        return Objects.requireNonNull(history.insert(row).id());
    }
}
