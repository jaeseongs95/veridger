// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongConsumer;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.HostKeyReads;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.workrule.WorkRuleHeadCache;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.RecordCaseResult;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Per-call state carried explicitly through {@link WriteContext} during a single {@link BatchService#batch}
 * transaction (no {@code ThreadLocal}). Tracks pre-pinned entities and pre-authorized {@code session_grant} targets so
 * batch operations never re-acquire locks out of canonical order, and buffers {@code ISSUE_CASE} and {@code HISTORY}
 * writes until after all operations complete so counter locks always follow
 * {@code DELIVERABLE -> ISSUE_CASE -> HISTORY}.
 */
final class BatchBuffer {

    record DeferredCase(long caseSlot, long historySlot) {
    }

    private record PendingCase(WriteContext ctx, IssueId issueId, String observation, @Nullable String evidence,
            @Nullable String quote, @Nullable Instant observedAt, @Nullable String attachment, ChangeSet changes,
            Instant now, int historyIndex, @Nullable String projectId) {
    }

    @AllArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class PendingHistory {
        private final WriteContext ctx;
        private HistoryWriter.@Nullable Entry entry;
    }

    /** An item that a save of the batch took out of a text, whose row is written with the history row of that save. */
    private record PendingDrop(String text, long historySlot) {
    }

    private record PendingReceipt(boolean replayed, @Nullable OperationKey operationKey, @Nullable AuthorId author,
            WriteResult result) {
    }

    private record RecordedVerification(String id, VerificationVerdict verdict, long verNo,
            List<VerificationRepository.Target> targets, List<VerificationRepository.Item> items) {
    }

    // both are filled by the operations, so what they hold is read after the locks of the batch
    @Getter(AccessLevel.PACKAGE)
    private final HostKeyReads hostKeys = new HostKeyReads();
    private final Map<CodeGroup, CodeCatalog> codeLists = new EnumMap<>(CodeGroup.class);
    private final Set<ProjectId> pinnedProjects;
    private final Set<IssueId> pinnedIssues;
    private final Set<SpecId> pinnedSpecs;
    private final Set<TaskId> pinnedTasks;
    private final Set<Target> authorizedGrants;
    private final Map<String, CodeDirection> heldRelationKinds;
    private final List<PendingCase> pendingCases = new ArrayList<>();
    private final List<PendingHistory> pendingHistories = new ArrayList<>();
    private final List<PendingReceipt> pendingReceipts = new ArrayList<>();
    private final List<Map.Entry<Long, LongConsumer>> afterHistory = new ArrayList<>();
    private final Set<String> retractions = new HashSet<>();
    private final Map<TestScopeRepository.Owner, Map<String, PendingDrop>> pendingDrops = new HashMap<>();
    private final List<RecordedVerification> recordedVerifications = new ArrayList<>();
    @Getter(AccessLevel.PACKAGE)
    private final WorkRuleHeadCache workRuleHeads = new WorkRuleHeadCache();

    BatchBuffer(Set<ProjectId> pinnedProjects, Set<IssueId> pinnedIssues, Set<SpecId> pinnedSpecs,
            Set<TaskId> pinnedTasks, Set<Target> authorizedGrants,
            Map<String, CodeDirection> heldRelationKinds) {
        this.pinnedProjects = new HashSet<>(pinnedProjects);
        this.pinnedIssues = new HashSet<>(pinnedIssues);
        this.pinnedSpecs = new HashSet<>(pinnedSpecs);
        this.pinnedTasks = new HashSet<>(pinnedTasks);
        this.authorizedGrants = Set.copyOf(authorizedGrants);
        this.heldRelationKinds = Map.copyOf(heldRelationKinds);
    }

    /** The buffer of a write that holds its rows itself and only writes its history together ({@link #appendHistory}). */
    static BatchBuffer ofHistory() {
        return new BatchBuffer(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Map.of());
    }

    /** Whether the code of the relation kind was held in this direction by the planner (Phase 1.6). */
    boolean hasHeldRelationKind(String kind, CodeDirection direction) {
        return direction == heldRelationKinds.get(kind);
    }

    /** The list of {@code group}, read once for all the operations of the batch: none of them changes a code. */
    CodeCatalog codeList(CommonCodeRepository codes, CodeGroup group) {
        return codeLists.computeIfAbsent(group, codes::catalog);
    }

    boolean hasPinnedProject(ProjectId id) {
        return pinnedProjects.contains(id);
    }

    boolean hasPinnedIssue(IssueId id) {
        return pinnedIssues.contains(id);
    }

    boolean hasPinnedSpec(SpecId id) {
        return pinnedSpecs.contains(id);
    }

    boolean hasPinnedTask(TaskId id) {
        return pinnedTasks.contains(id);
    }

    void markPinnedIssue(IssueId id) {
        pinnedIssues.add(id);
    }

    void markPinnedSpec(SpecId id) {
        pinnedSpecs.add(id);
    }

    void markPinnedTask(TaskId id) {
        pinnedTasks.add(id);
    }

    boolean isAuthorized(Target target) {
        return authorizedGrants.contains(target);
    }

    Optional<AuthorId> latestLinkAuthor(HistoryEntity entity, String entityId) {
        for (int i = pendingHistories.size() - 1; i >= 0; i--) {
            PendingHistory ph = pendingHistories.get(i);
            if (ph.entry != null && ph.entry.entity() == entity && Objects.equals(ph.entry.entityId(), entityId)
                    && ph.entry.op() == HistoryOp.LINK) {
                return Optional.of(ph.ctx.author());
            }
        }
        return Optional.empty();
    }

    long deferHistory(WriteContext ctx, HistoryWriter.Entry entry) {
        int index = pendingHistories.size();
        pendingHistories.add(new PendingHistory(ctx, entry));
        return slot(index);
    }

    DeferredCase deferCase(WriteContext ctx, IssueId issueId, String observation, @Nullable String evidence,
            @Nullable String quote, @Nullable Instant observedAt, @Nullable String attachment, ChangeSet changes,
            Instant now, @Nullable String projectId) {
        int historyIndex = pendingHistories.size();
        pendingHistories.add(new PendingHistory(ctx, null));
        int caseIndex = pendingCases.size();
        pendingCases.add(new PendingCase(ctx, issueId, observation, evidence, quote, observedAt, attachment, changes,
                now, historyIndex, projectId));
        return new DeferredCase(slot(caseIndex), slot(historyIndex));
    }

    /**
     * Runs {@code action} with the real id of the history row {@code historySlot} (a slot of {@link #deferHistory} or a real
     * id) once the history of the batch is written: for the rows that refer to a history row of the batch (the reason of a
     * completion without its checks, a
     * retraction). They take no number, so the order of the numbers stays as it is.
     */
    void afterHistory(long historySlot, LongConsumer action) {
        afterHistory.add(Map.entry(historySlot, action));
    }

    /**
     * Holds the items that the save of {@code historySlot} took out of the text of {@code owner}. Their rows refer to a history
     * row that the batch writes at its end, so until then what asks for the lost items reads them here.
     */
    void pendDrops(TestScopeRepository.Owner owner, List<TestItemRepository.Item> lost, long historySlot) {
        Map<String, PendingDrop> of = pendingDrops.computeIfAbsent(owner, _ -> new LinkedHashMap<>());
        lost.forEach(item -> of.put(item.key(), new PendingDrop(item.text(), historySlot)));
    }

    /** Forgets the pending losses of these items: a later operation of the batch brought them back. */
    void forgetDrops(TestScopeRepository.Owner owner, Collection<String> keys) {
        Map<String, PendingDrop> of = pendingDrops.get(owner);
        if (of != null) {
            of.keySet().removeAll(keys);
        }
    }

    /** Forgets every pending loss of the record, as when it leaves its project. */
    void forgetDrops(TestScopeRepository.Owner owner) {
        pendingDrops.remove(owner);
    }

    /** Whether the loss of the item that the save of {@code historySlot} made still stands. */
    boolean dropPends(TestScopeRepository.Owner owner, String key, long historySlot) {
        PendingDrop drop = pendingDrops.getOrDefault(owner, Map.of()).get(key);
        return drop != null && drop.historySlot() == historySlot;
    }

    /** What the save of the batch that lost the item changed, or empty when no save of the batch lost it. */
    Optional<ChangeSet> pendingLoss(TestScopeRepository.Owner owner, String key) {
        return Optional.ofNullable(pendingDrops.getOrDefault(owner, Map.of()).get(key))
                .map(drop -> Objects.requireNonNull(pendingHistories.get(index(drop.historySlot())).entry).changes());
    }

    /** The texts of the items that saves of the batch took out of the text of the record. */
    List<String> pendingDropTexts(TestScopeRepository.Owner owner) {
        return pendingDrops.getOrDefault(owner, Map.of()).values().stream().map(PendingDrop::text).toList();
    }

    /** Whether the batch retracts the verification record {@code id} for the first time (its retraction row is written last). */
    boolean claimRetraction(String id) {
        return retractions.add(id);
    }

    /** Verification record ids retracted earlier in this batch (not yet persisted to {@code verification_retraction}). */
    Set<String> retractedVerifications() {
        return retractions.isEmpty() ? Set.of() : Set.copyOf(retractions);
    }

    /** Records a verification created inside this batch in operation order so later gate checks honor its exact sequence. */
    void recordVerification(String id, VerificationVerdict verdict, long verNo,
            List<VerificationRepository.Target> targets, @Nullable List<VerificationRepository.Item> items) {
        recordedVerifications.add(new RecordedVerification(id, verdict, verNo, List.copyOf(targets),
                items == null ? List.of() : List.copyOf(items)));
    }

    /** Returns the recorded items of a verification created earlier in this batch, or empty if not from this batch. */
    Optional<List<VerificationRepository.Item>> recordedVerificationItems(String verificationId) {
        for (int i = recordedVerifications.size() - 1; i >= 0; i--) {
            RecordedVerification rec = recordedVerifications.get(i);
            if (Objects.equals(rec.id(), verificationId)) {
                return Optional.of(rec.items());
            }
        }
        return Optional.empty();
    }

    /**
     * The latest verification recorded for {@code (entity, targetId)} earlier in this batch, or empty if none. A batch cannot
     * retract a record of its own: a correction names the history row of the record, which the batch writes at its end.
     */
    Optional<VerificationRepository.Latest> latestRecordedVerification(DeliverableTarget entity, String targetId) {
        for (int i = recordedVerifications.size() - 1; i >= 0; i--) {
            RecordedVerification rec = recordedVerifications.get(i);
            for (VerificationRepository.Target target : rec.targets()) {
                if (target.entity() == entity && Objects.equals(target.id(), targetId)) {
                    return Optional.of(new VerificationRepository.Latest(rec.id(), rec.verdict(), rec.verNo()));
                }
            }
        }
        return Optional.empty();
    }

    void recordReplayed(WriteResult result) {
        pendingReceipts.add(new PendingReceipt(true, null, null, result));
    }

    void recordPendingReceipt(OperationKey operationKey, AuthorId author, WriteResult result) {
        pendingReceipts.add(new PendingReceipt(false, operationKey, author, result));
    }

    /**
     * Flushes deferred {@code ISSUE_CASE} rows, then deferred {@code HISTORY} rows (after entity, grant, and
     * {@code test_ms_summary} locks have been acquired), resolves final results with real surrogate IDs, and persists
     * all pending per-operation receipts.
     */
    List<WriteResult> flush(IdAllocator ids, IssueCaseRepository cases, HistoryWriter history,
            ReceiptService receipts) {
        long[] caseIds = new long[pendingCases.size()];
        if (!pendingCases.isEmpty()) {
            long firstCaseId = ids.reserveRange(Counter.ISSUE_CASE, pendingCases.size());
            for (int i = 0; i < pendingCases.size(); i++) {
                PendingCase pc = pendingCases.get(i);
                long caseId = firstCaseId + i;
                cases.insert(IssueCase.observe(caseId, pc.issueId(), pc.observation(), pc.evidence(), pc.quote(),
                        pc.observedAt(), pc.ctx().author(), pc.now()));
                caseIds[i] = caseId;
                String entityId = HistoryKey.caseEntityId(pc.issueId().value(), caseId);
                pendingHistories.get(pc.historyIndex()).entry = HistoryWriter.Entry
                        .of(HistoryEntity.ISSUE_CASE, entityId, HistoryOp.CREATE, pc.changes())
                        .withAttachment(pc.attachment())
                        .withOwner(pc.issueId().value())
                        .withProject(pc.projectId())
                        .withMilestonesOf(new EntryMilestones.Item(HistoryEntity.ISSUE, pc.issueId().value()));
            }
        }
        long[] historyIds = appendHistory(history);
        for (Map.Entry<Long, LongConsumer> pending : afterHistory) {
            pending.getValue().accept(resolve(pending.getKey(), historyIds));
        }
        List<WriteResult> results = new ArrayList<>(pendingReceipts.size());
        List<ReceiptService.Finished> toFinish = new ArrayList<>(pendingReceipts.size());
        for (PendingReceipt pr : pendingReceipts) {
            if (pr.replayed()) {
                results.add(pr.result());
            } else {
                WriteResult resolved = patch(pr.result(), caseIds, historyIds);
                toFinish.add(new ReceiptService.Finished(Objects.requireNonNull(pr.operationKey()),
                        Objects.requireNonNull(pr.author()), resolved));
                results.add(resolved);
            }
        }
        receipts.finishAll(toFinish);
        return results;
    }

    /** Writes the deferred history rows in their order and returns their ids. */
    long[] appendHistory(HistoryWriter history) {
        List<HistoryWriter.BatchItem> items = new ArrayList<>(pendingHistories.size());
        for (PendingHistory ph : pendingHistories) {
            items.add(new HistoryWriter.BatchItem(ph.ctx, Objects.requireNonNull(ph.entry)));
        }
        return history.appendAll(items);
    }

    private static long slot(int index) {
        return -(index + 1L);
    }

    private static int index(long slot) {
        return (int) (-slot - 1L);
    }

    static long resolve(long placeholder, long[] realIds) {
        return placeholder < 0 ? realIds[index(placeholder)] : placeholder;
    }

    private static @Nullable Long resolveNullable(@Nullable Long placeholder, long[] realIds) {
        return placeholder == null ? null : resolve(placeholder, realIds);
    }

    private static WriteResult patch(WriteResult result, long[] caseIds, long[] historyIds) {
        return switch (result) {
            case SaveResult r -> new SaveResult(r.status(), r.entity(), r.id(), r.version(),
                    resolve(r.historyId(), historyIds), r.author(), r.login());
            case TransitionResult r -> new TransitionResult(r.status(), r.entity(), r.id(), r.from(), r.to(),
                    r.version(), resolve(r.historyId(), historyIds), r.author(), r.login(), r.reviewReturn(), r.reviewReversal());
            case RecordDeliverableResult r -> new RecordDeliverableResult(r.status(), r.targetEntity(), r.targetId(),
                    r.deliverableId(), r.targetState(), r.ownerActorId(), r.version(),
                    resolve(r.historyId(), historyIds), resolveNullable(r.transitionHistoryId(), historyIds),
                    r.author(), r.login());
            case RecordCaseResult r -> {
                long caseId = resolve(r.caseId(), caseIds);
                yield new RecordCaseResult(r.status(), r.entity(), HistoryKey.caseEntityId(r.issue(), caseId), caseId,
                        r.issue(), resolve(r.historyId(), historyIds), r.author(), r.login());
            }
            case LinkResult r -> new LinkResult(r.status(), r.entity(), r.id(), r.removed(),
                    resolve(r.historyId(), historyIds), r.author(), r.login());
            case CorrectResult r -> new CorrectResult(r.status(), r.corrects(),
                    resolve(r.historyId(), historyIds), r.author(), r.login());
            case WriteResult.MilestoneResult r -> r;
            // ledger_adr_save is no operation of a batch: its result never holds a deferred history id
            case WriteResult.AdrResult r -> r;
            // bulk test sync / results are not operations of a batch
            case WriteResult.TestSyncResult r -> r;
            case WriteResult.TestResultsResult r -> r;
            case WriteResult.TestCaseSaveResult r -> new WriteResult.TestCaseSaveResult(r.status(), r.projectId(),
                    r.id(), r.kind(), r.title(), r.state(), r.version(), r.milestoneIds(),
                    resolve(r.historyId(), historyIds), r.author(), r.login());
            case WriteResult.TestLinkResult r -> new WriteResult.TestLinkResult(r.status(), r.projectId(), r.entity(),
                    r.id(), r.milestoneId(), r.action(), r.linkNo(), r.members(), r.left(), r.fromMilestoneId(),
                    r.links(), r.dropped(), r.retired(), resolve(r.historyId(), historyIds), r.author(), r.login());
            case WriteResult.PurposeResult r -> new WriteResult.PurposeResult(r.status(), r.projectId(), r.id(), r.state(),
                    r.version(), resolve(r.historyId(), historyIds), r.author(), r.login());
            case WriteResult.TestTagResult r -> new WriteResult.TestTagResult(r.status(), r.projectId(), r.code(),
                    r.name(), r.state(), r.version(), resolve(r.historyId(), historyIds), r.author(), r.login());
            case WriteResult.RecordVerificationResult r -> new WriteResult.RecordVerificationResult(r.status(), r.id(),
                    r.projectId(), r.result(), r.targets(), resolve(r.historyId(), historyIds), r.author(), r.login());
            case WriteResult.RuleProposeResult r -> r;
            case WriteResult.RulesAckResult r -> r;
            case WriteResult.RuleDecideResult r -> r;
            case WriteResult.RulesPublishResult r -> r;
        };
    }
}
