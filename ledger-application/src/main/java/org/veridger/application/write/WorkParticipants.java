// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.Snapshot;
import org.veridger.application.history.SpecHistory;
import org.veridger.application.history.TaskHistory;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.SessionKey;
import org.veridger.domain.value.TaskId;
import org.springframework.stereotype.Component;

/**
 * The sessions that took part in the work of a record, so that none of them judges it. A release criterion is judged on the
 * items linked to it, so the sessions of its work are also those that chose these items and those that worked on them, by the
 * rule that each item is judged by itself. Reviewing an item is no part of its work.
 */
@Component
class WorkParticipants {

    private final Rows rows;
    private final DeliverableRepository deliverables;
    private final IssueCaseRepository cases;
    private final MergeChainRepository mergeChain;
    private final LinkRepository links;
    private final HistoryRepository historyRows;
    private final HistoryQueryRepository historyQueries;
    private final ReviewReversals reversals;
    private final LedgerJson json;

    WorkParticipants(Rows rows, DeliverableRepository deliverables, IssueCaseRepository cases,
            MergeChainRepository mergeChain, LinkRepository links, HistoryRepository historyRows,
            HistoryQueryRepository historyQueries, ReviewReversals reversals, LedgerJson json) {
        this.rows = rows;
        this.deliverables = deliverables;
        this.cases = cases;
        this.mergeChain = mergeChain;
        this.links = links;
        this.historyRows = historyRows;
        this.historyQueries = historyQueries;
        this.reversals = reversals;
        this.json = json;
    }

    /** Every session that worked on the specification; {@code entries} is its whole history, oldest first. */
    List<SessionKey> ofSpec(Spec row, List<HistoryEntry> entries) {
        String id = row.id().value();
        List<SessionKey> sessions = new ArrayList<>(deliverableContributors(DeliverableTarget.SPEC, id));
        sessions.addAll(ownerContributors(HistoryEntity.SPEC, row.ownerActorId(), entries));
        sessions.addAll(creatorAndEditors(row.createdBy(), entries));
        sessions.addAll(new SpecHistory(reversals.workRows(HistoryEntity.SPEC, id, entries)).reports().reporters());
        return sessions;
    }

    /** Every session that worked on the task; {@code entries} is its whole history, oldest first. */
    List<SessionKey> ofTask(Task row, List<HistoryEntry> entries) {
        String id = row.id().value();
        List<SessionKey> sessions = new ArrayList<>(deliverableContributors(DeliverableTarget.TASK, id));
        sessions.addAll(ownerContributors(HistoryEntity.TASK, row.ownerActorId(), entries));
        sessions.addAll(creatorAndEditors(row.createdBy(), entries));
        sessions.addAll(new TaskHistory(reversals.workRows(HistoryEntity.TASK, id, entries)).reports().reporters());
        return sessions;
    }

    /**
     * Every session that wrote the criterion, linked an item to it or unlinked one from it, or worked on an item that is
     * linked to it now; {@code entries} is the whole history of the criterion, oldest first.
     */
    List<SessionKey> ofCriterion(Criterion row, List<HistoryEntry> entries) {
        List<SessionKey> sessions = creatorAndEditors(row.createdBy(), entries);
        historyQueries.linkAuthorsOf(HistoryEntity.CRITERION_LINK, row.id().value())
                .forEach(author -> sessions.add(author.sessionKey()));
        for (CriterionLink link : links.linksOf(row.id())) {
            sessions.add(Objects.requireNonNull(link.createdBy()).sessionKey());
            sessions.addAll(ofLinkedItem(link));
        }
        return sessions;
    }

    private List<SessionKey> ofLinkedItem(CriterionLink link) {
        if (link.issueId() != null) {
            Issue issue = rows.issue(link.issueId());
            List<SessionKey> sessions = new ArrayList<>(
                    deliverableContributors(DeliverableTarget.ISSUE, issue.id().value()));
            sessions.addAll(ofIssueWork(issue));
            return sessions;
        }
        if (link.specId() != null) {
            return ofSpec(rows.spec(link.specId()),
                    historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.SPEC, link.specId().value()));
        }
        TaskId task = Objects.requireNonNull(link.taskId());
        return ofTask(rows.task(task), historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.TASK, task.value()));
    }

    /**
     * Collects every session that recorded or amended a deliverable on the target entity.
     */
    List<SessionKey> deliverableContributors(DeliverableTarget target, String targetId) {
        List<Deliverable> rowsOfTarget = deliverables.findByTargetEntityAndTargetIdOrderById(target, targetId);
        List<SessionKey> contributors = new ArrayList<>();
        List<String> delivHistoryIds = new ArrayList<>(rowsOfTarget.size());
        for (Deliverable d : rowsOfTarget) {
            contributors.add(d.recordedBy().sessionKey());
            delivHistoryIds.add(HistoryKey.deliverableEntityId(target.token(), targetId, d.kind().value(),
                    d.deliverableRef()));
        }
        historyQueries.authorsOfEntities(HistoryEntity.DELIVERABLE, delivHistoryIds)
                .forEach(author -> contributors.add(author.sessionKey()));
        return contributors;
    }

    /** The session that created the entity (when known) and every session that edited it, from its loaded history. */
    private static List<SessionKey> creatorAndEditors(@Nullable ActorId createdBy, List<HistoryEntry> entries) {
        List<SessionKey> sessions = new ArrayList<>();
        if (createdBy != null) {
            sessions.add(createdBy.sessionKey());
        }
        for (HistoryEntry entry : entries) {
            if (entry.op() == HistoryOp.EDIT) {
                sessions.add(entry.authorId().sessionKey());
            }
        }
        return sessions;
    }

    /**
     * Collects every session that ever owned the entity across its current row and historical before-snapshots so
     * deliverable ownership changes cannot erase an earlier owner from self-verification checks. Reuses the already
     * loaded {@code entries} to avoid a second full-CLOB {@code history} query.
     */
    private List<SessionKey> ownerContributors(HistoryEntity entity, @Nullable ActorId currentOwner,
            List<HistoryEntry> entries) {
        List<SessionKey> owners = new ArrayList<>();
        if (currentOwner != null) {
            owners.add(currentOwner.sessionKey());
        }
        for (HistoryEntry entry : entries) {
            if (entry.beforeData() != null) {
                String beforeOwner = switch (entity) {
                    case ISSUE -> json.read(entry.beforeData(), Snapshot.IssueRow.class).ownerActorId();
                    case SPEC -> json.read(entry.beforeData(), Snapshot.SpecRow.class).ownerActorId();
                    case TASK -> json.read(entry.beforeData(), Snapshot.TaskRow.class).ownerActorId();
                    default -> null;
                };
                if (beforeOwner != null && !beforeOwner.isBlank()) {
                    owners.add(ActorId.ofStored(beforeOwner).sessionKey());
                }
            }
        }
        return owners;
    }

    /**
     * Every session that worked on the issue or on an issue merged into it, beside those of its own deliverables
     * ({@link #deliverableContributors}). Opening an issue is independent of the work that resolves it.
     */
    List<SessionKey> ofIssueWork(Issue row) {
        List<Issue> sources = new ArrayList<>(List.of(row));
        mergeChain.mergedInto(row.id()).forEach(merged -> sources.add(rows.issue(merged)));
        List<SessionKey> reporters = new ArrayList<>();
        for (Issue source : sources) {
            if (!Objects.equals(source.id(), row.id())) {
                reporters.addAll(deliverableContributors(DeliverableTarget.ISSUE, source.id().value()));
            }
            List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.ISSUE,
                    source.id().value());
            reporters.addAll(ownerContributors(HistoryEntity.ISSUE, source.ownerActorId(), entries));
            for (HistoryEntry entry : reversals.workRows(HistoryEntity.ISSUE, source.id().value(), entries)) {
                if (entry.op() == HistoryOp.EDIT) {
                    reporters.add(entry.authorId().sessionKey());
                } else if (entry.op() == HistoryOp.TRANSITION
                        && Objects.equals(IssueStatus.RESOLVED.name(), entry.toState())) {
                    reporters.add(entry.authorId().sessionKey());
                }
            }
            cases.findByIssueIdOrderById(source.id()).forEach(c -> reporters.add(c.recordedBy().sessionKey()));
        }
        return reporters;
    }
}
