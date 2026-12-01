// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.annotation.Version;
import org.springframework.data.relational.core.mapping.InsertOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/**
 * A project or workstream in the ledger. Sequential counters are advanced only by {@code IdAllocator}.
 */
@Table("project")
public record Project(@Id ProjectId id, ProjectCode code, String title, String displayName, @ReadOnlyProperty long nextIssueNo,
        @ReadOnlyProperty long nextSpecNo, @ReadOnlyProperty long nextTaskNo, int active, @Version long version,
        @CreatedBy @InsertOnlyProperty ActorId createdBy) {

    @PersistenceCreator
    public Project {
        title = TextRule.PROJECT_TITLE.required(title);
        displayName = displayName == null ? code.value() : TextRule.PROJECT_NAME.required(displayName);
        if (active != 0 && active != 1) {
            throw ValidationException.invalid("active", ValidationReason.OUT_OF_RANGE, "0", "1");
        }
    }

    public Project(ProjectId id, ProjectCode code, String title, String displayName, long nextIssueNo,
            long nextSpecNo, long nextTaskNo, long version, ActorId createdBy) {
        this(id, code, title, displayName, nextIssueNo, nextSpecNo, nextTaskNo, 1, version, createdBy);
    }

    /** A new project; the counters start at 0 and the project starts active in the database. */
    public static Project open(ProjectId id, ProjectCode code, String title) {
        return open(id, code, title, null);
    }

    public static Project open(ProjectId id, ProjectCode code, String title, String displayName) {
        return new Project(id, code, title, displayName, 0, 0, 0, 1, 0, null);
    }

    public boolean isActive() {
        return active != 0;
    }
}
