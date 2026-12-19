// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.ActorId;

/**
 * A link between two entities, with its structural kind and the kind of its history rows; links are the only rows that
 * are deleted (an UNLINK), and the history keeps the story. The {@code entity_id} and {@code owner_key} of those rows are
 * built and read back by the application's history key ({@code HistoryKey}), the one owner of that format.
 */
public sealed interface Link permits IssueTaskLink, IssueSpecLink, SpecTaskLink, IssueRelation, CriterionLink, IssueRuleLink {

    LinkKind kind();

    HistoryEntity historyEntity();

    ActorId createdBy();
}
