// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.AuthorId;

/**
 * Single-use OAuth 2.1 authorization handoff and hashed authorization code row in {@code oauth_auth_code}. Plaintext
 * handoff and authorization codes are never persisted.
 */
public record OAuthAuthCode(long id, String handoffHash, @Nullable String codeHash, String clientId, AuthorId authorId,
        String ownerIdentity, String redirectUri, @Nullable String clientState, String codeChallenge,
        String resourceUri, String grantedScopes, Instant issuedAt, Instant handoffExpiresAt,
        @Nullable Instant handedOffAt, Instant expiresAt, @Nullable Instant consumedAt, @Nullable String familyId) {

    public OAuthAuthCode {
        Objects.requireNonNull(handoffHash, "handoffHash");
        Objects.requireNonNull(clientId, "clientId");
        Objects.requireNonNull(authorId, "authorId");
        Objects.requireNonNull(ownerIdentity, "ownerIdentity");
        Objects.requireNonNull(redirectUri, "redirectUri");
        Objects.requireNonNull(codeChallenge, "codeChallenge");
        Objects.requireNonNull(resourceUri, "resourceUri");
        Objects.requireNonNull(grantedScopes, "grantedScopes");
        Objects.requireNonNull(issuedAt, "issuedAt");
        Objects.requireNonNull(handoffExpiresAt, "handoffExpiresAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
}
