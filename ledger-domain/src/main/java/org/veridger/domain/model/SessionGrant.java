// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/**
 * Permission of one author to write one scope of one project. Grants are never deleted. {@code activeKey} is a
 * never-null key under a plain UNIQUE constraint: {@code author|project|scope} while live, {@code revoked:<id>}
 * once revoked, so a live grant exists at most once per key and any number of revoked ones may coexist.
 */
@Table("session_grant")
public record SessionGrant(@Id Long id, AuthorId authorId, ProjectId projectId, @Column("grant_scope") Scope scope,
        AuthorId grantedBy, Instant grantedAt, @Nullable Instant expiresAt, @Nullable Instant revokedAt,
        @Nullable Instant lastUsedAt, @Nullable String note, String activeKey, long sessionNo) implements SelfConsistent {

    @PersistenceCreator
    public SessionGrant {
    }

    public SessionGrant(Long id, AuthorId authorId, ProjectId projectId, Scope scope, AuthorId grantedBy,
            Instant grantedAt, @Nullable Instant expiresAt, @Nullable Instant revokedAt, @Nullable Instant lastUsedAt,
            @Nullable String note, String activeKey) {
        this(id, authorId, projectId, scope, grantedBy, grantedAt, expiresAt, revokedAt, lastUsedAt, note, activeKey, 1);
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(expiresAt != null && !expiresAt.isAfter(grantedAt), "expires_at",
                        ValidationReason.MUST_BE_AFTER_GRANT_TIME)
                .when(revokedAt != null && revokedAt.isBefore(grantedAt), "revoked_at",
                        ValidationReason.MUST_NOT_BE_BEFORE, "granted_at")
                .list();
    }

    public static String liveKey(AuthorId author, ProjectId project, Scope scope) {
        return author.value() + "|" + project.value() + "|" + scope.token();
    }

    public static String revokedKey(long id) {
        return "revoked:" + id;
    }

    /** A new live grant. */
    public static SessionGrant issue(long id, AuthorId author, ProjectId project, Scope scope, AuthorId by,
            Instant now, @Nullable Instant expiresAt, @Nullable String note) {
        return issue(id, author, project, scope, by, now, expiresAt, note, 1);
    }

    public static SessionGrant issue(long id, AuthorId author, ProjectId project, Scope scope, AuthorId by,
            Instant now, @Nullable Instant expiresAt, @Nullable String note, long sessionNo) {
        return new SessionGrant(id, author, project, scope, by, now, expiresAt, null, null,
                TextRule.GRANT_NOTE.optional(note), liveKey(author, project, scope), sessionNo);
    }
}
