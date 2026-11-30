// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.Objects;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.TaskId;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.relational.core.mapping.InsertOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

/** Link between an issue and a task ({@code issue_task}). */
@Table("issue_task")
public record IssueTaskLink(IssueId issueId, TaskId taskId, @CreatedBy @InsertOnlyProperty ActorId createdBy)
        implements Link {

    public IssueTaskLink {
        Objects.requireNonNull(issueId);
        Objects.requireNonNull(taskId);
    }

    public IssueTaskLink(IssueId issueId, TaskId taskId) {
        this(issueId, taskId, null);
    }

    @Override
    public LinkKind kind() {
        return LinkKind.ISSUE_TASK;
    }

    @Override
    public HistoryEntity historyEntity() {
        return HistoryEntity.ISSUE_TASK;
    }

    @Override
    public String historyId() {
        return issueId.value() + "|" + taskId.value();
    }

    @Override
    public String historyOwner() {
        return issueId.value();
    }
}
