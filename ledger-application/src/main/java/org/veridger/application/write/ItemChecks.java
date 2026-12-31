// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.tests.RecordItems;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.VisibleText;

/**
 * The items of the text of a specification or a task ({@link RecordItems}) as the writes see them. A text may not hold the same
 * item twice. An item that a save takes out of the text is recorded, so the reviewer sees what the record no longer asks for: a
 * record whose cases all pass could otherwise be made complete by deleting the criteria that have none. A reviewer who returns the
 * work may ask such items back, and the work is not complete until its text has each of them again and a test case is linked to it
 * (for a specification, one that is active; for a task, one that is met in its test scope); only the owner at the admin console can complete it without them, for a reason.
 */
@Component
@RequiredArgsConstructor
class ItemChecks {

    /** The field of a return that names the items asked back. */
    static final String ITEMS_TO_RETURN = "items_to_return";

    private final TestItemRepository items;
    private final TestScopeRepository links;
    private final TestGate testGate;
    private final TestCaseRepository cases;
    private final HistoryRepository historyRows;
    private final LedgerJson json;
    private final RecordItems recordItems;

    /** Refuses a text that holds an item twice. */
    void requireDistinct(String field, @Nullable String text) {
        RecordItems.repeated(recordItems.of(text)).ifPresent(repeated -> {
            throw ValidationException.invalid(field, ValidationReason.DUPLICATE_ITEM, repeated);
        });
    }

    /** The digests that a return gives in {@link #ITEMS_TO_RETURN}, each once; null when it gives none. */
    static @Nullable List<String> named(@Nullable List<@Nullable String> raw) {
        if (raw == null) {
            return null;
        }
        if (raw.isEmpty()) {
            throw ValidationException.invalid(ITEMS_TO_RETURN, ValidationReason.REQUIRED);
        }
        List<String> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            String at = ITEMS_TO_RETURN + "[" + i + "]";
            String key = VisibleText.text(at, raw.get(i), false, true);
            if (key == null) {
                throw ValidationException.invalid(at, ValidationReason.REQUIRED);
            }
            if (out.contains(key)) {
                throw ValidationException.invalid(at, ValidationReason.LISTED_TWICE, key);
            }
            out.add(key);
        }
        return List.copyOf(out);
    }

    /**
     * Records the items that the save of {@code historyId} took out of the text, and forgets the losses of those that are back. The
     * gates of a later operation of a batch see both at once. In a batch the row of a loss is written only when the history of the
     * batch is, which it refers to; until then the batch holds it ({@link BatchBuffer#pendDrops}).
     */
    void saved(WriteContext ctx, HistoryEntity entity, String id, String project, @Nullable String before, @Nullable String after,
            long historyId) {
        List<RecordItems.Item> now = recordItems.of(after);
        Set<String> present = new HashSet<>();
        now.forEach(item -> present.add(item.key()));
        List<TestItemRepository.Item> lost = recordItems.of(before).stream().filter(item -> !present.contains(item.key()))
                .map(item -> new TestItemRepository.Item(item.key(), item.text())).toList();
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        items.undrop(owner, present);
        BatchBuffer batch = ctx.batch();
        if (batch == null) {
            if (!lost.isEmpty()) {
                items.drop(owner, project, lost, historyId);
            }
            return;
        }
        batch.forgetDrops(owner, present);
        if (lost.isEmpty()) {
            return;
        }
        batch.pendDrops(owner, lost, historyId);
        batch.afterHistory(historyId, realId -> {
            List<TestItemRepository.Item> still = lost.stream()
                    .filter(item -> batch.dropPends(owner, item.key(), historyId)).toList();
            if (!still.isEmpty()) {
                items.drop(owner, project, still, realId);
            }
        });
    }

    /** The record left its project: the losses that the batch still holds for it are not written. */
    void left(WriteContext ctx, HistoryEntity entity, String id) {
        BatchBuffer batch = ctx.batch();
        if (batch != null) {
            batch.forgetDrops(new TestScopeRepository.Owner(entity.name(), id));
        }
    }

    /**
     * A link was moved from the item {@code replaced}, which the text lost, to the item {@code into}: forgets that loss, the
     * item being reworded, when {@code into} came with the save that took the old one out or after it. An item that was in the
     * text before that save is another item, so the loss stays in sight.
     */
    void reworded(WriteContext ctx, TestScopeRepository.Owner owner, String replaced, String into) {
        String field = Objects.equals(owner.entity(), HistoryEntity.SPEC.name()) ? "acceptance_criteria" : "success_condition";
        BatchBuffer batch = ctx.batch();
        // a save of this batch may have made the loss: its history row is not written yet
        Optional<ChangeSet> pending = batch == null ? Optional.empty() : batch.pendingLoss(owner, replaced);
        pending.or(() -> items.dropsOf(owner).stream().filter(drop -> Objects.equals(drop.key(), replaced)).findFirst()
                        .flatMap(drop -> historyRows.findById(drop.historyId()))
                        .map(loss -> json.read(loss.changes(), ChangeSet.class)))
                .map(changes -> changes.entries().get(field))
                .filter(change -> recordItems.of(change.before()).stream().noneMatch(item -> Objects.equals(item.key(), into)))
                .ifPresent(_ -> {
                    items.undrop(owner, List.of(replaced));
                    if (batch != null) {
                        batch.forgetDrops(owner, List.of(replaced));
                    }
                });
    }

    /** Asks back the items of these digests, each of which the text must have lost, with the return of {@code historyId}. */
    void demand(HistoryEntity entity, String id, String project, List<String> keys, long historyId) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        Map<String, TestItemRepository.Change> lost = new LinkedHashMap<>();
        items.dropsOf(owner).forEach(drop -> lost.put(drop.key(), drop));
        List<TestItemRepository.Item> asked = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            TestItemRepository.Change drop = lost.get(keys.get(i));
            if (drop == null) {
                throw ValidationException.invalid(ITEMS_TO_RETURN + "[" + i + "]", ValidationReason.ITEM_NOT_DROPPED,
                        keys.get(i));
            }
            asked.add(new TestItemRepository.Item(drop.key(), drop.text()));
        }
        items.demand(owner, project, asked, historyId);
    }

    /** Forgets what the undone return of {@code historyId} asked back; the digests that it had. */
    List<String> lift(HistoryEntity entity, String id, long historyId) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<String> keys = items.demandsOf(owner).stream().filter(d -> d.historyId() == historyId)
                .map(TestItemRepository.Change::key).toList();
        items.undemand(owner, keys);
        return keys;
    }

    /** The counts that a completion past the items asked back was decided on: the milestone of its links, when it has one. */
    record Waived(@Nullable String milestoneId, TestTally tally) {
    }

    /**
     * Refuses the completion of a specification or a task while an item that a reviewer asked back is not in its text, or no test
     * case is linked to it (for a task: none that is met in its test scope). The owner at the admin console goes past it with
     * {@code waiverReason}; answers what that reason let through, or null when nothing was.
     */
    @Nullable Waived requireReturned(WriteContext ctx, HistoryEntity entity, String id, String project, @Nullable String text,
            @Nullable String waiverReason) {
        Returned returned = returned(entity, id, project, text);
        if (returned.missing().isEmpty()) {
            return null;
        }
        if (waiverReason != null && ctx.session().console()) {
            return returned.counted();
        }
        List<String> missing = returned.missing();
        throw new TransitionException(TransitionCode.ITEMS_NOT_RETURNED,
                List.of(entity.token(), id, String.join(" | ", missing)),
                Map.of("target", List.of(entity.token(), id), "items", missing));
    }

    /** The texts of the items asked back that hold the completion, with the counts of a waiver of them. */
    private record Returned(List<String> missing, Waived counted) {
    }

    /** The texts of the items asked back that hold the completion of the record with this text. */
    List<String> notReturned(HistoryEntity entity, String id, String project, @Nullable String text) {
        return returned(entity, id, project, text).missing();
    }

    private Returned returned(HistoryEntity entity, String id, String project, @Nullable String text) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestItemRepository.Change> asked = items.demandsOf(owner);
        if (asked.isEmpty()) {
            return new Returned(List.of(), new Waived(null, TestTally.EMPTY));
        }
        Set<String> present = new HashSet<>();
        recordItems.of(text).forEach(item -> present.add(item.key()));
        List<TestScopeRepository.Link> linked = links.links(project, owner);
        String milestone = entity != HistoryEntity.TASK || linked.isEmpty() ? null
                : Objects.requireNonNull(linked.getFirst().milestoneId());
        // the results of a milestone that the task left meet nothing asked back, as at the test gate
        Map<String, TestStanding> standing = milestone == null || testGate.left(project, entity, id, milestone) ? Map.of()
                : testGate.standingsOf(owner, project, milestone);
        List<TestScopeRepository.Link> named = linked.stream()
                .filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE && l.itemKey() != null).toList();
        // a retired case checks nothing, so a link to one does not bring an item back
        Set<String> active = new HashSet<>();
        cases.casesOfProject(project, named.stream().map(TestScopeRepository.Link::pattern).toList()).forEach((caseId, c) -> {
            if (c.state() == TestCaseState.ACTIVE) {
                active.add(caseId);
            }
        });
        List<String> missing = asked.stream().filter(d -> !present.contains(d.key()) || named.stream()
                .filter(l -> Objects.equals(d.key(), l.itemKey()))
                .noneMatch(l -> active.contains(l.pattern()) && (entity != HistoryEntity.TASK
                        || standing.getOrDefault(l.pattern(), TestStanding.NOT_RUN).satisfied())))
                .map(TestItemRepository.Change::text).toList();
        return new Returned(missing, new Waived(milestone, TestTally.of(standing.values())));
    }
}
