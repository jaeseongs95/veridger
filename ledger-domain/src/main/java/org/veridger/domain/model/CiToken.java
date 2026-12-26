// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.AuthorId;

/**
 * Project-scoped CI test upload token ({@code test_ci_token}). Only the SHA-256 hash and the first 8 characters after
 * {@code vdu_} are stored; plaintext tokens never enter the database.
 */
public record CiToken(String id, String projectId, @Nullable String milestoneId, String label, String tokenPrefix,
        String tokenHash, @Pattern(regexp = CiToken.UPLOAD_SCOPE) String allowedScope, String createdBy, Instant createdAt,
        Instant expiresAt,
        @Nullable Instant lastUsedAt, @Nullable Instant revokedAt, @Nullable String revokedBy) implements SelfConsistent {

    public static final String PREFIX = "vdu_";
    public static final String UPLOAD_SCOPE = "TEST_UPLOAD";

    public CiToken {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(tokenPrefix, "tokenPrefix");
        Objects.requireNonNull(tokenHash, "tokenHash");
        Objects.requireNonNull(allowedScope, "allowedScope");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(!expiresAt.isAfter(createdAt), "expires_at", ValidationReason.MUST_BE_AFTER, "created_at")
                .when(revokedAt != null && revokedAt.isBefore(createdAt), "revoked_at",
                        ValidationReason.MUST_NOT_BE_BEFORE, "created_at")
                .when((revokedAt == null) != (revokedBy == null), "revoked_by", ValidationReason.REQUIRED_WHEN_SET, "revoked_at")
                .list();
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public boolean isLive(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public AuthorId authorId() {
        return AuthorId.of(AuthorId.CI_PREFIX + id);
    }
}
