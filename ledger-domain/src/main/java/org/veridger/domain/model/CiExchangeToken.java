// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.AuthorId;

/**
 * Short-lived database-verified credential minted by {@code POST /api/ci/oidc/exchange} ({@code test_ci_exchange}).
 * Plaintext tokens start with {@code vdc_}; only the SHA-256 hash is stored.
 */
public record CiExchangeToken(String id, String trustId, String projectId, String tokenHash, String allowedScopes,
        String ciSubject, @Nullable String ciRef, @Nullable String ciCommit, Instant createdAt, Instant expiresAt,
        @Nullable Instant revokedAt) {

    public static final String PREFIX = "vdc_";
    public static final String UPLOAD_ONLY = "TEST_UPLOAD";
    public static final String UPLOAD_AND_SYNC = "TEST_UPLOAD TEST_SYNC";

    public CiExchangeToken {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(trustId, "trustId");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(tokenHash, "tokenHash");
        Objects.requireNonNull(allowedScopes, "allowedScopes");
        Objects.requireNonNull(ciSubject, "ciSubject");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public boolean isLive(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public boolean allowsSync() {
        return UPLOAD_AND_SYNC.equals(allowedScopes);
    }

    public AuthorId authorId() {
        return AuthorId.of(AuthorId.CI_OIDC_PREFIX + trustId);
    }
}
