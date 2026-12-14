// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthKeyRequestRepository;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;

/**
 * Reconciles on-disk Ed25519 public key metadata with {@code oauth_signing_key} in a single serialized transaction
 * (never touching files on disk inside {@code @Transactional}).
 */
@Service
@Transactional
public class OAuthKeyBootstrapService {

    private final OAuthSigningKeyRepository signingKeys;
    private final OAuthKeyRequestRepository keyRequests;
    private final IdAllocator ids;
    private final Clock clock;

    public OAuthKeyBootstrapService(OAuthSigningKeyRepository signingKeys, IdAllocator ids, Clock clock) {
        this(signingKeys, null, ids, clock);
    }

    @Autowired
    public OAuthKeyBootstrapService(OAuthSigningKeyRepository signingKeys, OAuthKeyRequestRepository keyRequests,
            IdAllocator ids, Clock clock) {
        this.signingKeys = signingKeys;
        this.keyRequests = keyRequests;
        this.ids = ids;
        this.clock = clock;
    }

    /** Whether at least one unfulfilled owner key-rotation request is queued. */
    @Transactional(readOnly = true)
    public boolean hasPendingRotationRequest() {
        return keyRequests != null && !keyRequests.findPending().isEmpty();
    }

    /**
     * Serializes startup key reconciliation on {@link Counter#OAUTH_SIGNING_KEY}, registers any newly generated disk
     * keys, demotes stale {@code ACTIVE} rows missing from disk to {@code VERIFY_ONLY}, and returns the active key. A
     * {@code RETIRED} row keeps its state: when no key on disk is live the reconciliation fails.
     */
    public OAuthSigningKey reconcileDatabase(List<LoadedKey> diskKeys) {
        return reconcileDatabase(diskKeys, null);
    }

    /**
     * Reconciles on-disk keys with {@code oauth_signing_key}. When {@code forcedActiveKeyId} is non-null and present in
     * {@code diskKeys}, prior {@code ACTIVE} keys are demoted to {@code VERIFY_ONLY}, {@code forcedActiveKeyId} becomes
     * {@code ACTIVE}, and all pending {@code oauth_key_request} rows are marked fulfilled.
     */
    public OAuthSigningKey reconcileDatabase(List<LoadedKey> diskKeys, String forcedActiveKeyId) {
        if (diskKeys == null || diskKeys.isEmpty()) {
            throw ValidationException.invalid("diskKeys", ValidationReason.REQUIRED);
        }
        ids.next(Counter.OAUTH_SIGNING_KEY);
        Instant now = clock.instant();
        Map<String, LoadedKey> onDisk = new LinkedHashMap<>();
        for (LoadedKey key : diskKeys) {
            onDisk.put(key.keyId(), key);
        }

        boolean forcingRotation = forcedActiveKeyId != null && onDisk.containsKey(forcedActiveKeyId);
        List<OAuthSigningKey> existing = signingKeys.findAllOrdered();
        Map<String, OAuthSigningKey> byId = new LinkedHashMap<>();
        OAuthSigningKey chosenActive = null;

        for (OAuthSigningKey row : existing) {
            byId.put(row.keyId(), row);
            if (row.state() == OAuthKeyState.ACTIVE) {
                boolean keepActive = !forcingRotation && onDisk.containsKey(row.keyId()) && chosenActive == null;
                boolean alreadyForced = forcingRotation && Objects.equals(row.keyId(), forcedActiveKeyId);
                if (keepActive || alreadyForced) {
                    chosenActive = row;
                } else {
                    signingKeys.transitionState(row.keyId(), OAuthKeyState.ACTIVE, OAuthKeyState.VERIFY_ONLY, null);
                }
            }
        }

        if (forcingRotation && chosenActive == null) {
            LoadedKey forced = onDisk.get(forcedActiveKeyId);
            OAuthSigningKey existingForced = byId.get(forcedActiveKeyId);
            if (existingForced == null) {
                chosenActive = new OAuthSigningKey(forced.keyId(), forced.publicKey(), OAuthKeyState.ACTIVE, now, null);
                signingKeys.insert(chosenActive);
                byId.put(chosenActive.keyId(), chosenActive);
            } else if (existingForced.state() == OAuthKeyState.VERIFY_ONLY) {
                signingKeys.transitionState(existingForced.keyId(), OAuthKeyState.VERIFY_ONLY, OAuthKeyState.ACTIVE,
                        null);
                chosenActive = new OAuthSigningKey(existingForced.keyId(), existingForced.publicKey(),
                        OAuthKeyState.ACTIVE, existingForced.createdAt(), null);
                byId.put(chosenActive.keyId(), chosenActive);
            }
        }

        for (LoadedKey diskKey : diskKeys) {
            OAuthSigningKey existingRow = byId.get(diskKey.keyId());
            if (existingRow == null) {
                OAuthKeyState initialState = chosenActive == null ? OAuthKeyState.ACTIVE : OAuthKeyState.VERIFY_ONLY;
                OAuthSigningKey inserted = new OAuthSigningKey(diskKey.keyId(), diskKey.publicKey(), initialState, now,
                        null);
                signingKeys.insert(inserted);
                if (chosenActive == null) {
                    chosenActive = inserted;
                }
            } else if (chosenActive == null && existingRow.state() == OAuthKeyState.VERIFY_ONLY) {
                signingKeys.transitionState(existingRow.keyId(), OAuthKeyState.VERIFY_ONLY, OAuthKeyState.ACTIVE, null);
                chosenActive = new OAuthSigningKey(existingRow.keyId(), existingRow.publicKey(), OAuthKeyState.ACTIVE,
                        existingRow.createdAt(), null);
            }
        }

        if (chosenActive == null) {
            // every key on disk is RETIRED: a retired key never signs or verifies again, so the startup refuses it
            // rather than bring it back (the startup leaves retired keys out of the keys it loads and makes a new one)
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE,
                    List.of("oauth signing keys on disk are all retired"));
        }
        if (forcingRotation && keyRequests != null) {
            keyRequests.fulfillAllPending(now, chosenActive.keyId());
        }
        return chosenActive;
    }

    /** Lists the {@code ACTIVE} and {@code VERIFY_ONLY} public key rows. */
    @Transactional(readOnly = true)
    public List<OAuthSigningKey> listVerifyingKeys() {
        return signingKeys.findVerifyingOrdered();
    }

    /**
     * Lists the public key rows that the JWKS publishes now: the verifying keys, and the {@code RETIRED} keys that may
     * still verify an access token of {@code tokenLifetime} (see {@link OAuthSigningKey#canVerifyAt}).
     */
    @Transactional(readOnly = true)
    public List<OAuthSigningKey> listVerifyingKeys(Duration tokenLifetime) {
        return signingKeys.findPublishedOrdered(clock.instant().minus(tokenLifetime));
    }

    /** The ids of the retired keys, which the startup leaves out of the keys it loads from disk. */
    @Transactional(readOnly = true)
    public Set<String> retiredKeyIds() {
        return Set.copyOf(signingKeys.findRetiredKeyIds());
    }
}
