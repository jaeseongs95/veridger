// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import java.util.ArrayList;
import java.util.List;
import org.veridger.domain.rule.HistoryEntity;

/**
 * Which milestones a history row is of. The write names them from its command: the records whose milestones the row has (all that
 * each is linked to when the write is done), or the milestones that the row is about, and the links that the write itself made
 * or removed. A removed link is of the row too.
 *
 * @param items     the records whose milestones the row has
 * @param about     the milestones that the row is about: one, or two for a row that moves something between them
 * @param changes   the links that the write made or removed with this row
 */
public record EntryMilestones(List<Item> items, List<String> about, List<LinkChange> changes) {

    /** A record that can be linked to milestones. */
    public record Item(HistoryEntity kind, String id) {
    }

    /** A link that the write made ({@code linked}) or removed. */
    public record LinkChange(String projectId, Item item, String milestoneId, boolean linked) {
    }

    private static final EntryMilestones NONE = new EntryMilestones(List.of(), List.of(), List.of());

    public EntryMilestones {
        items = List.copyOf(items);
        about = List.copyOf(about);
        changes = List.copyOf(changes);
    }

    /** The milestones of a row of the record itself; a kind of record that has none of its own gives none. */
    static EntryMilestones of(HistoryEntity entity, String entityId) {
        return switch (entity) {
            case ISSUE, SPEC, TASK, ADR, TEST_CASE -> ofItems(List.of(new Item(entity, entityId)));
            case MILESTONE -> ofMilestone(entityId);
            case ISSUE_CASE, ISSUE_TASK, ISSUE_SPEC, ISSUE_RELATION, ISSUE_RULE_LINK, SPEC_TASK, CRITERION, CRITERION_LINK,
                    ADR_LINK, DELIVERABLE, VERIFICATION, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK,
                    PURPOSE -> NONE;
        };
    }

    static EntryMilestones ofItems(List<Item> items) {
        return new EntryMilestones(items, List.of(), List.of());
    }

    static EntryMilestones ofMilestone(String milestoneId) {
        return ofMilestones(List.of(milestoneId));
    }

    static EntryMilestones ofMilestones(List<String> milestoneIds) {
        return new EntryMilestones(List.of(), milestoneIds, List.of());
    }

    EntryMilestones with(LinkChange change) {
        List<LinkChange> all = new ArrayList<>(changes);
        all.add(change);
        return new EntryMilestones(items, about, all);
    }
}
