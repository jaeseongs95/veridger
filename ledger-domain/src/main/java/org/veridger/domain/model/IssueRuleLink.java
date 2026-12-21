// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.relational.core.mapping.InsertOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.workrule.WorkRuleId;

/** Violation link between an issue and a work rule ({@code issue_rule_link}). */
@Table("issue_rule_link")
public record IssueRuleLink(IssueId issueId, WorkRuleId ruleId,
        @CreatedBy @InsertOnlyProperty @Nullable ActorId createdBy) implements Link {

    public IssueRuleLink {
        Objects.requireNonNull(issueId);
        Objects.requireNonNull(ruleId);
    }

    public IssueRuleLink(IssueId issueId, WorkRuleId ruleId) {
        this(issueId, ruleId, null);
    }

    @Override
    public LinkKind kind() {
        return LinkKind.ISSUE_RULE;
    }

    @Override
    public HistoryEntity historyEntity() {
        return HistoryEntity.ISSUE_RULE_LINK;
    }
}
