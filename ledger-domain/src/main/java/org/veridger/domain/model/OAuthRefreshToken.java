// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.Objects;

/** Single-use hashed refresh token row in {@code oauth_refresh_token}. */
public record OAuthRefreshToken(String tokenHash, String familyId, Instant issuedAt, Instant rotatedAt) {

    public OAuthRefreshToken {
        Objects.requireNonNull(tokenHash, "tokenHash");
        Objects.requireNonNull(familyId, "familyId");
        Objects.requireNonNull(issuedAt, "issuedAt");
    }

    /** True when the refresh token has not yet been rotated. */
    public boolean isUnrotated() {
        return rotatedAt == null;
    }
}
