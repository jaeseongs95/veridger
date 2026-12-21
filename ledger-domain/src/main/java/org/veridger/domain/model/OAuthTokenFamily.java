// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;

/**
 * OAuth 2.1 refresh-token rotation family and active authorization session in {@code oauth_token_family}. Access-token
 * verification checks this row in read-only mode so revocation immediately cuts off all read and write MCP calls.
 */
public record OAuthTokenFamily(String familyId, String clientId, AuthorId authorId, String resourceUri,
        String grantedScopes, String approvedBy, Instant createdAt, Instant refreshedAt, Instant expiresAt,
        @Nullable Instant revokedAt, @Nullable String revokedBy, @Nullable OAuthRevocationReason revocationReason) {

    public OAuthTokenFamily {
        Objects.requireNonNull(familyId, "familyId");
        Objects.requireNonNull(clientId, "clientId");
        Objects.requireNonNull(authorId, "authorId");
        Objects.requireNonNull(resourceUri, "resourceUri");
        Objects.requireNonNull(grantedScopes, "grantedScopes");
        Objects.requireNonNull(approvedBy, "approvedBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(refreshedAt, "refreshedAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    /** True when the family is neither revoked nor past its absolute expiry at {@code now}. */
    public boolean isLiveAt(Instant now) {
        Objects.requireNonNull(now, "now");
        return revokedAt == null && expiresAt.isAfter(now);
    }

    /**
     * The end of the connection: the instant from which it can no longer authenticate. With a refresh token that is still
     * unused ({@code refreshable}) that is its expiry; without one it can only use the last access token issued for it,
     * which {@code refreshedAt} dates (the code exchange, or the last refresh), so it ends with that token
     * ({@code refreshedAt + accessTokenTtl}) when that comes before the expiry.
     */
    public Instant endsAt(boolean refreshable, Duration accessTokenTtl) {
        Objects.requireNonNull(accessTokenTtl, "accessTokenTtl");
        if (refreshable) {
            return expiresAt;
        }
        Instant lastAccessExpiry = refreshedAt.plus(accessTokenTtl);
        return lastAccessExpiry.isBefore(expiresAt) ? lastAccessExpiry : expiresAt;
    }

    /** True when the family is not revoked and the connection can still authenticate at {@code now} ({@link #endsAt}). */
    public boolean isLiveAt(Instant now, boolean refreshable, Duration accessTokenTtl) {
        Objects.requireNonNull(now, "now");
        return revokedAt == null && endsAt(refreshable, accessTokenTtl).isAfter(now);
    }
}
