// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.Snapshot;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Link;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;

/** The rows of the links between issues, specifications, tasks and work rules: one statement for each kind of link. */
@Component
@RequiredArgsConstructor
class ItemLinks {

    private final LinkRepository links;
    private final HistoryRepository historyRows;

    /** Stores a link; false when it is stored already. */
    boolean add(Link link) {
        return switch (link) {
            case IssueTaskLink l -> links.add(l);
            case IssueSpecLink l -> links.add(l);
            case SpecTaskLink l -> links.add(l);
            case IssueRelation l -> links.add(l);
            case IssueRuleLink l -> links.add(l);
        };
    }

    /** Deletes a link; false when there is none. */
    boolean remove(Link link) {
        return switch (link) {
            case IssueTaskLink l -> links.remove(l.issueId(), l.taskId());
            case IssueSpecLink l -> links.remove(l.issueId(), l.specId());
            case SpecTaskLink l -> links.remove(l.specId(), l.taskId());
            case IssueRelation l -> links.remove(l);
            case IssueRuleLink l -> links.remove(l.issueId(), l.ruleId());
        };
    }

    /** The row of a link as it is stored, for the history of its removal. */
    Optional<Snapshot> stored(WriteContext ctx, Link link) {
        return switch (link) {
            case IssueTaskLink l -> links.tasksOf(l.issueId()).stream()
                    .filter(x -> Objects.equals(x.taskId(), l.taskId()))
                    .findFirst().map(Snapshot.IssueTaskRow::of);
            case IssueSpecLink l -> links.specsOfIssue(l.issueId()).contains(l.specId().value())
                    ? Optional.of(new Snapshot.IssueSpecRow(l.issueId().value(), l.specId().value(),
                            latestCreator(ctx, HistoryEntity.ISSUE_SPEC, HistoryKey.entityId(l))))
                    : Optional.empty();
            case SpecTaskLink l -> links.tasksOfSpec(l.specId()).contains(l.taskId().value())
                    ? Optional.of(new Snapshot.SpecTaskRow(l.specId().value(), l.taskId().value(),
                            latestCreator(ctx, HistoryEntity.SPEC_TASK, HistoryKey.entityId(l))))
                    : Optional.empty();
            case IssueRelation l -> links.relationsOf(l.a()).stream()
                    .filter(x -> Objects.equals(x.a(), l.a()) && Objects.equals(x.b(), l.b())
                            && Objects.equals(x.relation(), l.relation()))
                    .findFirst().map(Snapshot.IssueRelationRow::of);
            case IssueRuleLink l -> links.rulesOfIssue(l.issueId()).stream()
                    .filter(x -> Objects.equals(x.ruleId(), l.ruleId()))
                    .findFirst().map(Snapshot.IssueRuleRow::of);
        };
    }

    private String latestCreator(WriteContext ctx, HistoryEntity entity, String historyId) {
        if (ctx.isBatched()) {
            Optional<AuthorId> buffered = Objects.requireNonNull(ctx.batch()).latestLinkAuthor(entity, historyId);
            if (buffered.isPresent()) {
                return buffered.orElseThrow().value();
            }
        }
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(entity, historyId);
        for (int i = entries.size() - 1; i >= 0; i--) {
            HistoryEntry entry = entries.get(i);
            if (entry.op() == HistoryOp.LINK || entry.op() == HistoryOp.IMPORT) {
                return entry.authorId().value();
            }
        }
        return AuthorId.OWNER.value();
    }
}
