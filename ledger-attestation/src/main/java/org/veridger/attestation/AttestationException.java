// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.io.Serial;
import org.jspecify.annotations.Nullable;

/**
 * An attestation or a public key that cannot be used. The reason says which check failed; the message never carries
 * a token, a signature or any key material.
 */
public final class AttestationException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Which check failed. */
    public enum Reason {
        /** The text is not a token of this format (wrong shape, bad encoding, wrong sizes). */
        MALFORMED,
        /** The signature does not belong to the claims and the key. */
        SIGNATURE_INVALID,
        /**
         * A key cannot be used: a public key text that is no Ed25519 key in X.509 form, a private key text that is no canonical
         * PKCS#8 Ed25519 key, a key object of another algorithm, or a private and a public key that are not one pair.
         */
        KEY_INVALID,
        /** The text is meant as the block of the hook command host-key but is not one (a line is missing, repeated, unknown or empty, or the server is not a server name). */
        KEY_BLOCK_INVALID,
        /** The fingerprint line of the block is not the fingerprint of its public key: the block was changed or is made up. */
        KEY_BLOCK_FINGERPRINT
    }

    private final Reason reason;

    public AttestationException(Reason reason, @Nullable Throwable cause) {
        super(reason.name(), cause);
        this.reason = reason;
    }

    public AttestationException(Reason reason) {
        this(reason, null);
    }

    public Reason reason() {
        return reason;
    }
}
