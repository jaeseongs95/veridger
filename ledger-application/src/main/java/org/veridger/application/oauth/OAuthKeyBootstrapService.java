// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthKeyRequestRepository;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.ErrorPhrase;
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
@RequiredArgsConstructor
public class OAuthKeyBootstrapService {

    private final OAuthSigningKeyRepository signingKeys;
    private final OAuthKeyRequestRepository keyRequests;
    private final IdAllocator ids;
    private final Clock clock;

    /** Whether at least one unfulfilled owner key-rotation request is queued. */
    @Transactional(readOnly = true)
    public boolean hasPendingRotationRequest() {
        return !keyRequests.findPending().isEmpty();
    }

    /**
     * Serializes startup key reconciliation on {@link Counter#OAUTH_SIGNING_KEY}, registers any newly generated disk
     * keys, demotes stale {@code ACTIVE} rows missing from disk to {@code VERIFY_ONLY}, and returns the active key. A
     * key that stopped signing keeps its state: when only such keys are on disk the reconciliation fails.
     */
    public OAuthSigningKey reconcileDatabase(@Nullable List<LoadedKey> diskKeys) {
        return reconcileDatabase(diskKeys, null);
    }

    /**
     * Reconciles on-disk keys with {@code oauth_signing_key}. When {@code forcedActiveKeyId} is non-null and present in
     * {@code diskKeys}, prior {@code ACTIVE} keys are demoted to {@code VERIFY_ONLY}, {@code forcedActiveKeyId} becomes
     * {@code ACTIVE}, and all pending {@code oauth_key_request} rows are marked fulfilled.
     */
    public OAuthSigningKey reconcileDatabase(@Nullable List<LoadedKey> diskKeys, @Nullable String forcedActiveKeyId) {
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
        Set<String> known = new HashSet<>();
        OAuthSigningKey chosenActive = null;

        for (OAuthSigningKey row : existing) {
            known.add(row.keyId());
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

        if (forcingRotation && !known.contains(forcedActiveKeyId)) {
            LoadedKey forced = onDisk.get(forcedActiveKeyId);
            chosenActive = new OAuthSigningKey(forced.keyId(), forced.publicKey(), OAuthKeyState.ACTIVE, now, null);
            signingKeys.insert(chosenActive);
            known.add(chosenActive.keyId());
        }

        for (LoadedKey diskKey : diskKeys) {
            if (!known.contains(diskKey.keyId())) {
                OAuthKeyState initialState = chosenActive == null ? OAuthKeyState.ACTIVE : OAuthKeyState.VERIFY_ONLY;
                OAuthSigningKey inserted = new OAuthSigningKey(diskKey.keyId(), diskKey.publicKey(), initialState, now,
                        null);
                signingKeys.insert(inserted);
                if (chosenActive == null) {
                    chosenActive = inserted;
                }
            }
        }

        if (chosenActive == null) {
            // no key on disk may sign: a key that stopped signing never signs again, so the startup refuses it rather
            // than bring it back (the startup leaves such keys out of the keys it loads and makes a new one)
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE,
                    List.of(ErrorPhrase.NO_SIGNING_KEY.text()));
        }
        if (forcingRotation) {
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

    /**
     * The ids of the keys that stopped signing ({@code VERIFY_ONLY} and {@code RETIRED}), which the startup leaves out of
     * the keys it loads from disk. The tokens they signed are verified with the public keys of the database.
     */
    @Transactional(readOnly = true)
    public Set<String> retiredKeyIds() {
        return Set.copyOf(signingKeys.findKeyIdsThatStoppedSigning());
    }
}
