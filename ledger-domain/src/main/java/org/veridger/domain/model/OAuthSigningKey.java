// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * Public metadata of an OAuth 2.1 Ed25519 signing key stored in {@code oauth_signing_key}. Private key material never
 * enters the database.
 */
public record OAuthSigningKey(String keyId, String publicKey, OAuthKeyState state, Instant createdAt,
        @Nullable Instant retiredAt) implements SelfConsistent {

    public OAuthSigningKey {
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(publicKey, "publicKey");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(retiredAt != null && retiredAt.isBefore(createdAt), "retired_at",
                        ValidationReason.MUST_NOT_BE_BEFORE, "created_at")
                .list();
    }

    /** True when the key may verify existing tokens ({@code ACTIVE} or {@code VERIFY_ONLY}). */
    public boolean canVerify() {
        return state == OAuthKeyState.ACTIVE || state == OAuthKeyState.VERIFY_ONLY;
    }

    /**
     * True when the key may verify a token at {@code now}: an {@code ACTIVE} or {@code VERIFY_ONLY} key always, a
     * {@code RETIRED} key until {@code tokenLifetime} after it was retired, as long as an access token it issued before
     * then can still be valid.
     */
    public boolean canVerifyAt(Instant now, Duration tokenLifetime) {
        if (canVerify()) {
            return true;
        }
        // the state is RETIRED here
        return retiredAt != null && now.isBefore(retiredAt.plus(tokenLifetime));
    }
}
