// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * Pending OAuth 2.1 consent binding ({@code oauth_pending_consent}): ties a rendered consent form to its exact
 * authorization parameters and owner identity so stale or racing submissions fail with {@code OAUTH_CONSENT_CHANGED}
 * without consuming another consent.
 */
public record OAuthPendingConsent(String consentId, String clientId, String ownerIdentity, String redirectUri,
        @Nullable String clientState, String codeChallenge, String resourceUri, String grantedScopes, Instant createdAt,
        Instant expiresAt, @Nullable Instant consumedAt) implements SelfConsistent {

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

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(!expiresAt.isAfter(createdAt), "expires_at", ValidationReason.MUST_BE_AFTER, "created_at")
                .list();
    }

    public boolean isLive(Instant now) {
        return consumedAt == null && expiresAt.isAfter(now);
    }
}
