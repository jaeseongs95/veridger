// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.MilestoneEvidenceRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneNameOrder;
import org.veridger.domain.value.ProjectId;

/**
 * Numbers the milestones that the schema upgrade gave a temporary sort order (zero or below): each project gets 1..n in the
 * order its milestones were made, as far as the ledger recorded it. {@code ledger-cli migrate} runs it after the schema files,
 * and the import of an earlier major release at its end, through {@link MilestoneOrderBackfill}.
 *
 * <p>The time a milestone was made is taken from the most exact record there is:
 * <ul>
 * <li>exact: the history row of its creation (from 15.0.0 on) or the stored answer of the batch write that created it (the
 *     earliest of these);
 * <li>otherwise an upper bound: the earliest history row that created or linked an item of the project to a milestone of its
 *     current name, or created a criterion of it under its current name (a milestone exists before anything names it; a row
 *     under an earlier name of a renamed milestone is not matched).
 * </ul>
 * Milestones without any record come first, by their name ({@link MilestoneNameOrder}), then by id; then the others by that
 * time, then name, then id. So the latest milestone gets the largest value.
 *
 * <p>A record that cannot be read (the changes of a history row, the stored answer of a batch write) is a damaged row, not a
 * missing record: it would move a milestone without a signal, so the numbering stops with INTEGRITY_VIOLATION naming the row and
 * numbers nothing of that project (the receipts are read before any project).
 *
 * <p>Each project is one transaction: its project row is pinned (Tier 1, as every change of a milestone pins it), its milestones
 * are read again and renumbered. A project whose milestones are all numbered is left alone, so a run that stopped part way is
 * completed by the next one and a second run changes nothing. No history row is written for the numbering: it records no
 * decision of an author.
 */
@Service
@Transactional
public class MilestoneOrderNumbering {

    private record Placed(MilestoneRepository.Placement milestone, @Nullable Instant madeAt) {
    }

    private static final Comparator<Placed> ORDER = Comparator
            .comparing((Placed p) -> p.madeAt() != null)
            .thenComparing(Placed::madeAt, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(p -> p.milestone().name(), MilestoneNameOrder.ASCENDING)
            .thenComparing(p -> p.milestone().id());

    private final MilestoneRepository milestones;
    private final MilestoneEvidenceRepository evidence;
    private final ProjectPinner projectPinner;
    private final LedgerJson json;

    public MilestoneOrderNumbering(MilestoneRepository milestones, MilestoneEvidenceRepository evidence,
            ProjectPinner projectPinner, LedgerJson json) {
        this.milestones = milestones;
        this.evidence = evidence;
        this.projectPinner = projectPinner;
        this.json = json;
    }

    /** The projects with a milestone that is not numbered yet, in the order of their ids. */
    public List<String> projectsToNumber() {
        return milestones.projectsToNumber();
    }

    /**
     * Numbers the milestones of one project in one transaction, or returns null when they are all numbered already (another
     * run numbered them since the projects were listed).
     *
     * @param createdByReceipts the earliest receipt that created each milestone (milestone id to its time)
     */
    public MilestoneOrderBackfill.@Nullable Numbered number(String project, Map<String, Instant> createdByReceipts) {
        projectPinner.pin(ProjectId.of(project));
        List<MilestoneRepository.Placement> current = milestones.placements(project);
        if (current.stream().allMatch(m -> m.sortOrder() > 0)) {
            return null;
        }
        Map<String, Instant> exact = new HashMap<>(evidence.creations(project));
        createdByReceipts.forEach((id, at) -> exact.merge(id, at, MilestoneOrderNumbering::earlier));
        Map<String, Instant> bound = upperBounds(project, current);
        List<Placed> placed = new ArrayList<>(current.size());
        for (MilestoneRepository.Placement milestone : current) {
            Instant at = exact.containsKey(milestone.id()) ? exact.get(milestone.id()) : bound.get(milestone.id());
            placed.add(new Placed(milestone, at));
        }
        placed.sort(ORDER);
        Map<String, Long> order = new LinkedHashMap<>();
        for (int i = 0; i < placed.size(); i++) {
            MilestoneRepository.Placement milestone = placed.get(i).milestone();
            long value = i + 1L;
            if (milestone.sortOrder() != value) {
                order.put(milestone.id(), value);
            }
        }
        milestones.renumber(project, order);
        int byRecord = (int) placed.stream().filter(p -> p.madeAt() != null).count();
        return new MilestoneOrderBackfill.Numbered(project, placed.size(), byRecord, placed.size() - byRecord);
    }

    /** The earliest history row of the project that names each milestone under its current name (milestone id to time). */
    private Map<String, Instant> upperBounds(String project, List<MilestoneRepository.Placement> current) {
        Map<String, String> idByName = new HashMap<>();
        Map<String, String> nameById = new HashMap<>();
        current.forEach(m -> {
            idByName.put(m.name(), m.id());
            nameById.put(m.id(), m.name());
        });
        Map<String, String> criterionMilestones = evidence.criterionMilestones(project);
        Map<String, Instant> out = new HashMap<>();
        for (MilestoneEvidenceRepository.Mention mention : evidence.mentions(project)) {
            String named = milestoneAfter(mention);
            if (named == null) {
                continue;
            }
            String milestoneId;
            if (Objects.equals(HistoryEntity.CRITERION.name(), mention.entity())) {
                // the creation of a criterion of the milestone, and only when it named the milestone under the name it has now
                if (!Objects.equals(HistoryOp.CREATE.name(), mention.op())) {
                    continue;
                }
                milestoneId = criterionMilestones.get(mention.entityId());
                if (milestoneId == null || !Objects.equals(nameById.get(milestoneId), named)) {
                    continue;
                }
            } else {
                milestoneId = idByName.get(named);
                if (milestoneId == null) {
                    continue;
                }
            }
            out.merge(milestoneId, mention.occurredAt(), MilestoneOrderNumbering::earlier);
        }
        return out;
    }

    /**
     * The milestone name a history row names as the new value of its {@code milestone} change, or {@code null}. The changes of a
     * row are JSON written by the ledger or carried over from an older one; changes that cannot be read are INTEGRITY_VIOLATION
     * naming the row.
     */
    private @Nullable String milestoneAfter(MilestoneEvidenceRepository.Mention mention) {
        ChangeSet read = json.readStored(mention.changes(), ChangeSet.class, "history row " + mention.id());
        var change = read.entries().get("milestone");
        return change == null ? null : change.after();
    }

    /**
     * The earliest stored answer of a batch write that created each milestone (milestone id to its time), over all projects; an
     * answer that cannot be read is INTEGRITY_VIOLATION naming its receipt.
     */
    public Map<String, Instant> createdByReceipts() {
        Map<String, Instant> out = new HashMap<>();
        for (MilestoneEvidenceRepository.Receipt receipt : evidence.milestoneReceipts()) {
            Object tree = json.readStored(receipt.response(), Object.class,
                    "request receipt " + receipt.operationKey() + " of " + receipt.authorId());
            collectCreated(tree, receipt.createdAt(), out);
        }
        return out;
    }

    /** Every object of the answer that names a milestone id it created; an answer of a whole batch holds one per operation. */
    private static void collectCreated(Object node, Instant at, Map<String, Instant> out) {
        if (node instanceof Map<?, ?> object) {
            if (object.get("milestone_id") instanceof String id && Boolean.TRUE.equals(object.get("created"))) {
                out.merge(id, at, MilestoneOrderNumbering::earlier);
            }
            object.values().forEach(value -> collectCreated(value, at, out));
        } else if (node instanceof List<?> list) {
            list.forEach(value -> collectCreated(value, at, out));
        }
    }

    private static Instant earlier(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }
}
