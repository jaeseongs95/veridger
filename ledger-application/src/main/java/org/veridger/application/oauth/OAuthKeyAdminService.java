// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;

/**
 * The owner's retirement of an OAuth signing key ({@code ledger-cli oauth-key-retire}). A retired key never signs again
 * and is never brought back by the startup; it still verifies the access tokens it issued before its retirement for
 * the access-token lifetime, the longest such a token can be valid, and then leaves the JWKS and the verification (see
 * {@link OAuthSigningKey#canVerifyAt}). Refresh tokens are not signed, so the sessions of the clients go on with tokens
 * of the active key.
 *
 * <p>The active key is refused: the running server signs with it, so another key takes its place first (remove its
 * file from the key directory and restart the server). The retirement takes the number {@link Counter#OAUTH_SIGNING_KEY}
 * first, as the startup reconciliation does, so the two never interleave.
 */
@Service
@Transactional
public class OAuthKeyAdminService {

    private static final int KEY_ID_MAX = 32;

    /** What a retirement did. */
    public enum RetireOutcome {
        /** The key was {@code VERIFY_ONLY} and is now {@code RETIRED}. */
        RETIRED,
        /** The key was retired before; nothing changed. */
        ALREADY_RETIRED
    }

    /** The retired key, what the call did and when the key was retired. */
    public record Retired(String keyId, RetireOutcome outcome, Instant retiredAt) {
    }

    private final OAuthSigningKeyRepository signingKeys;
    private final IdAllocator ids;
    private final Clock clock;

    public OAuthKeyAdminService(OAuthSigningKeyRepository signingKeys, IdAllocator ids, Clock clock) {
        this.signingKeys = signingKeys;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * Retires the signing key {@code keyId}.
     *
     * @throws ValidationException {@code OAUTH_KEY_ACTIVE} for the active key; a blank or too long id
     * @throws LookupException NOT_FOUND when there is no such key
     */
    public Retired retire(String keyId) {
        if (keyId == null || keyId.isBlank()) {
            throw ValidationException.invalid("key_id", ValidationReason.REQUIRED);
        }
        String trimmed = keyId.strip();
        if (trimmed.length() > KEY_ID_MAX) {
            throw ValidationException.invalid("key_id", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(KEY_ID_MAX));
        }
        ids.next(Counter.OAUTH_SIGNING_KEY);
        OAuthSigningKey key = signingKeys.findByKeyId(trimmed)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oauth_signing_key", trimmed)));
        return switch (key.state()) {
            case RETIRED -> new Retired(key.keyId(), RetireOutcome.ALREADY_RETIRED, key.retiredAt());
            case ACTIVE -> throw ValidationException.invalid("key_id", ValidationReason.OAUTH_KEY_ACTIVE);
            case VERIFY_ONLY -> {
                Instant now = clock.instant();
                if (!signingKeys.transitionState(key.keyId(), OAuthKeyState.VERIFY_ONLY, OAuthKeyState.RETIRED, now)) {
                    throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                            List.of("oauth_signing_key " + key.keyId()));
                }
                yield new Retired(key.keyId(), RetireOutcome.RETIRED, now);
            }
        };
    }
}
