// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthKeyRequestRepository;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The owner's retirement of an OAuth signing key ({@code ledger-cli oauth-key-retire}). A retired key never signs again
 * and is never brought back by the startup; it still verifies the access tokens it issued before its retirement for
 * the access-token lifetime, the longest such a token can be valid, and then leaves the JWKS and the verification (see
 * {@link OAuthSigningKey#canVerifyAt}). Refresh tokens are not signed, so the sessions of the clients go on with tokens
 * of the active key.
 *
 * <p>The active key is refused: the running server signs with it, so another key takes its place first (remove its
 * file from the key directory and restart the server).
 *
 * <p>A retirement is recorded in the owner audit trail ({@code OAUTH_KEY_RETIRED}, the key id as its subject) in its
 * transaction. As every owner operation without a grant, it takes the number of {@link Counter#OWNER_AUDIT} first, then
 * {@link Counter#OAUTH_SIGNING_KEY}, which the startup reconciliation takes as well (it never takes the audit number), so
 * the two never interleave. A refused retirement, and a call for a key retired before, change nothing and write no row.
 */
@Service
@Transactional
public class OAuthKeyAdminService {

    private static final int KEY_ID_MAX = 32;
    private static final int NOTE_MAX = 400;
    /** Minimum interval between signing-key rotation requests. */
    public static final Duration ROTATION_COOLDOWN = Duration.ofMinutes(5);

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
    private final OAuthKeyRequestRepository keyRequests;
    private final IdAllocator ids;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public OAuthKeyAdminService(OAuthSigningKeyRepository signingKeys, IdAllocator ids, OwnerAuditWriter audit,
            Clock clock) {
        this(signingKeys, null, ids, audit, clock);
    }

    @Autowired
    public OAuthKeyAdminService(OAuthSigningKeyRepository signingKeys, OAuthKeyRequestRepository keyRequests,
            IdAllocator ids, OwnerAuditWriter audit, Clock clock) {
        this.signingKeys = signingKeys;
        this.keyRequests = keyRequests;
        this.ids = ids;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Retires the signing key {@code keyId} on behalf of {@code actor}.
     *
     * @throws ValidationException {@code OAUTH_KEY_ACTIVE} for the active key; a blank or too long id
     * @throws LookupException NOT_FOUND when there is no such key
     * @throws ConflictException CONCURRENT_MODIFICATION when the state of the key changed after it was read (also by a
     *                           retirement of the same key that finished first); the transaction, with its audit number,
     *                           is rolled back
     */
    public Retired retire(String keyId, OwnerIdentity actor) {
        if (keyId == null || keyId.isBlank()) {
            throw ValidationException.invalid("key_id", ValidationReason.REQUIRED);
        }
        String trimmed = keyId.strip();
        if (trimmed.length() > KEY_ID_MAX) {
            throw ValidationException.invalid("key_id", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(KEY_ID_MAX));
        }
        OAuthSigningKey key = signingKeys.findByKeyId(trimmed)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oauth_signing_key", trimmed)));
        return switch (key.state()) {
            case RETIRED -> new Retired(key.keyId(), RetireOutcome.ALREADY_RETIRED, key.retiredAt());
            case ACTIVE -> throw ValidationException.invalid("key_id", ValidationReason.OAUTH_KEY_ACTIVE);
            case VERIFY_ONLY -> audit.recordFirst(actor, OwnerAction.OAUTH_KEY_RETIRED, key.keyId(), () -> {
                ids.next(Counter.OAUTH_SIGNING_KEY);
                Instant now = clock.instant();
                if (!signingKeys.transitionState(key.keyId(), OAuthKeyState.VERIFY_ONLY, OAuthKeyState.RETIRED, now)) {
                    // the transaction rolls back, so the audit row whose number was taken is not written either
                    throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                            List.of("oauth_signing_key " + key.keyId()));
                }
                return new Retired(key.keyId(), RetireOutcome.RETIRED, now);
            }, done -> "retired_at=" + done.retiredAt());
        };
    }

    /**
     * Records a signing-key rotation request for the MCP server to fulfill on its next startup, without touching any
     * private key material in the admin web or CLI process. Rate-limited so at most one unfulfilled request can exist
     * and requests are spaced by {@link #ROTATION_COOLDOWN}.
     */
    public OAuthKeyRequest requestRotation(String note, OwnerIdentity actor) {
        String trimmedNote = note == null || note.isBlank() ? null : note.strip();
        if (trimmedNote != null && trimmedNote.length() > NOTE_MAX) {
            throw ValidationException.invalid("note", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(NOTE_MAX));
        }
        OAuthKeyRequest created = audit.recordFirst(actor, OwnerAction.OAUTH_KEY_ROTATE, "oauth-signing-key", () -> {
            if (!keyRequests.findPending().isEmpty()) {
                throw new ConflictException(ConflictCode.OAUTH_KEY_ROTATE_LIMIT, List.of("oauth_key_request"));
            }
            Instant now = clock.instant();
            Optional<Instant> latest = keyRequests.latestRequestedAt();
            if (latest.isPresent() && now.isBefore(latest.orElseThrow().plus(ROTATION_COOLDOWN))) {
                throw new ConflictException(ConflictCode.OAUTH_KEY_ROTATE_LIMIT, List.of("oauth_key_request"));
            }
            byte[] bytes = new byte[8];
            random.nextBytes(bytes);
            String id = "kr_" + HexFormat.of().formatHex(bytes);
            OAuthKeyRequest row = new OAuthKeyRequest(id, actor.value(), now, null, null, trimmedNote);
            keyRequests.insert(row);
            return row;
        }, req -> "rotation=" + req.id() + (trimmedNote == null ? "" : " note=" + trimmedNote));
        OAuthOperationsLog.keyRotationRequested(created.id(), actor.value());
        return created;
    }

    @Transactional(readOnly = true)
    public List<OAuthSigningKey> listAllKeys() {
        return signingKeys.findAllOrdered();
    }

    @Transactional(readOnly = true)
    public List<OAuthKeyRequest> listRecentRequests(int limit) {
        if (keyRequests == null) {
            return List.of();
        }
        return keyRequests.findRecent(Math.max(1, Math.min(limit, 50)));
    }

    @Transactional(readOnly = true)
    public List<OAuthKeyRequest> listPendingRequests() {
        if (keyRequests == null) {
            return List.of();
        }
        return keyRequests.findPending();
    }
}
