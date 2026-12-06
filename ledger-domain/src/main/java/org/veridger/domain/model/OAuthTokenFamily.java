// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.Objects;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;

/**
 * OAuth 2.1 refresh-token rotation family and active authorization session in {@code oauth_token_family}. Access-token
 * verification checks this row in read-only mode so revocation immediately cuts off all read and write MCP calls.
 */
public record OAuthTokenFamily(String familyId, String clientId, AuthorId authorId, String resourceUri,
        String grantedScopes, String approvedBy, Instant createdAt, Instant refreshedAt, Instant expiresAt,
        Instant revokedAt, String revokedBy, OAuthRevocationReason revocationReason) {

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
}
