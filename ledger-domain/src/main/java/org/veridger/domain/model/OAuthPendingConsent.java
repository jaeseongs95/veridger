// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Pending OAuth 2.1 consent binding ({@code oauth_pending_consent}): ties a rendered consent form to its exact
 * authorization parameters and owner identity so stale or racing submissions fail with {@code OAUTH_CONSENT_CHANGED}
 * without consuming another consent.
 */
public record OAuthPendingConsent(String consentId, String clientId, String ownerIdentity, String redirectUri,
        @Nullable String clientState, String codeChallenge, String resourceUri, String grantedScopes, Instant createdAt,
        Instant expiresAt, @Nullable Instant consumedAt) {

    public OAuthPendingConsent {
        Objects.requireNonNull(consentId, "consentId");
        Objects.requireNonNull(clientId, "clientId");
        Objects.requireNonNull(ownerIdentity, "ownerIdentity");
        Objects.requireNonNull(redirectUri, "redirectUri");
        Objects.requireNonNull(codeChallenge, "codeChallenge");
        Objects.requireNonNull(resourceUri, "resourceUri");
        Objects.requireNonNull(grantedScopes, "grantedScopes");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public boolean isLive(Instant now) {
        return consumedAt == null && expiresAt.isAfter(now);
    }
}
