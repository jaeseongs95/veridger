// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;

/**
 * Registered OAuth 2.1 client row in {@code oauth_client}. When confidential, only the SHA-256 hex digest of the
 * secret is stored in {@code secretHash}.
 */
public record OAuthClient(String clientId, @Nullable String secretHash, String clientName, List<String> redirectUris,
        OAuthRegistrationKind registrationKind, OAuthClientAuthMethod authMethod, Instant createdAt, String createdBy,
        @Nullable Instant revokedAt, @Nullable String revokedBy) {

    public OAuthClient {
        Objects.requireNonNull(clientId, "clientId");
        Objects.requireNonNull(clientName, "clientName");
        redirectUris = List.copyOf(Objects.requireNonNull(redirectUris, "redirectUris"));
        Objects.requireNonNull(registrationKind, "registrationKind");
        Objects.requireNonNull(authMethod, "authMethod");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
    }

    /** True when the client has not been revoked. */
    public boolean isLive() {
        return revokedAt == null;
    }
}
