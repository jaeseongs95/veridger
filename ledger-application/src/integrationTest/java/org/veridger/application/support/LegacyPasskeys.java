// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.domain.model.OwnerPasskey;

/**
 * A live passkey that is in the database without going through {@link PasskeyService#save}: what an installation that was made
 * before the one-passkey rule holds when it has two or more. The service refuses to register a second passkey. A test that
 * needs several live ones therefore writes the rows the way the earlier version did, through the repository: the closing of one
 * of two, the refusal on top of an old set, the race of two revocations.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LegacyPasskeys {

    private static final String OWNER = "passkey:owner";

    /** Stores the passkey as a live row, with the fingerprint and the time the service would have given it. */
    public static void insert(LedgerAppContext ctx, NewPasskey passkey) {
        ctx.txVoid(() -> ctx.bean(PasskeyRepository.class).insert(new OwnerPasskey(passkey.credentialId(), passkey.userId(),
                passkey.publicKey(), passkey.signatureCount(), passkey.uvInitialized(), passkey.backupEligible(),
                passkey.backupState(), passkey.transports(), passkey.attestationObject(),
                passkey.label() == null ? "passkey" : passkey.label().strip(),
                PasskeyService.fingerprint(passkey.publicKey()), OWNER, ctx.clock().instant())));
    }
}
