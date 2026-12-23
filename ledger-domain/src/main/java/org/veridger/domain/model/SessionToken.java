// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.TextRule;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * An opaque bearer token binding a standard HTTP MCP client to a declared {@link AuthorId} without requiring
 * vendor-specific hooks. Only {@code tokenHash} (64-char lower-case SHA-256 hex) and short {@code tokenPrefix}
 * are stored.
 */
@Table("session_token")
public record SessionToken(@Id Long id, AuthorId authorId, String tokenHash, String tokenPrefix, AuthorId issuedBy,
        Instant issuedAt, @Nullable Instant expiresAt, @Nullable Instant revokedAt, @Nullable Instant lastUsedAt,
        @Nullable String note) implements SelfConsistent {

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(expiresAt != null && !expiresAt.isAfter(issuedAt), "expires_at",
                        ValidationReason.MUST_BE_AFTER_GRANT_TIME)
                .when(revokedAt != null && revokedAt.isBefore(issuedAt), "revoked_at",
                        ValidationReason.MUST_NOT_BE_BEFORE, "issued_at")
                .list();
    }

    public static SessionToken issue(long id, AuthorId author, String tokenHash, String tokenPrefix, AuthorId by,
            Instant now, @Nullable Instant expiresAt, @Nullable String note) {
        return new SessionToken(id, author, tokenHash, tokenPrefix, by, now, expiresAt, null, null,
                TextRule.GRANT_NOTE.optional(note));
    }
}
