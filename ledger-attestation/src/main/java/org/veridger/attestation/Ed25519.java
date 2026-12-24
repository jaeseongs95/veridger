// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.util.Base64;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The one Ed25519 signature and the one base64url text of this module: the attestation token and the compact JWS both sign, verify
 * and read their parts here, and the key file of the hook checks its pair here ({@link Ed25519Jws#requirePair}), so all of them
 * accept the same encodings and fail the same way.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Ed25519 {

    private static final String ALGORITHM = "Ed25519";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final byte[] PAIR_PROBE = "veridger/ed25519/pair-probe".getBytes(StandardCharsets.US_ASCII);

    /**
     * The signature of {@code data} by {@code key}.
     *
     * @throws IllegalArgumentException when the key cannot sign with Ed25519
     */
    static byte[] sign(byte[] data, PrivateKey key) {
        try {
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(key);
            signer.update(data);
            return signer.sign();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 signature", failure);
        } catch (InvalidKeyException | SignatureException failure) {
            throw new IllegalArgumentException("The key cannot sign with Ed25519", failure);
        }
    }

    /**
     * Checks that {@code signature} is the signature of {@code data} by the holder of {@code key}.
     *
     * @throws AttestationException {@code KEY_INVALID} when the key is no Ed25519 public key, {@code SIGNATURE_INVALID} when the
     *     signature does not match or cannot be read
     */
    static void verify(byte[] data, byte[] signature, PublicKey key) {
        boolean valid;
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(key);
            verifier.update(data);
            valid = verifier.verify(signature);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 signature", failure);
        } catch (InvalidKeyException failure) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID, failure);
        } catch (SignatureException failure) {
            throw new AttestationException(AttestationException.Reason.SIGNATURE_INVALID, failure);
        }
        if (!valid) {
            throw new AttestationException(AttestationException.Reason.SIGNATURE_INVALID);
        }
    }

    /**
     * Checks that {@code privateKey} and {@code publicKey} are one pair: a fixed message signed with the first verifies with the
     * second.
     *
     * @throws AttestationException {@code KEY_INVALID} when either is no Ed25519 key or the two do not belong together
     */
    static void requirePair(PrivateKey privateKey, PublicKey publicKey) {
        byte[] signature;
        try {
            signature = sign(PAIR_PROBE, privateKey);
        } catch (IllegalArgumentException notAKey) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID, notAKey);
        }
        try {
            verify(PAIR_PROBE, signature, publicKey);
        } catch (AttestationException notThePair) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID, notThePair);
        }
    }

    /** {@code bytes} as base64url without padding. */
    static String encode(byte[] bytes) {
        return ENCODER.encodeToString(bytes);
    }

    /**
     * The bytes of {@code part}, which must be their canonical base64url text: no padding, no other alphabet, and no stray bits
     * in its last character, so that one byte string has one text.
     *
     * @throws AttestationException {@code MALFORMED} otherwise
     */
    static byte[] decodeCanonical(String part) {
        byte[] bytes;
        try {
            bytes = DECODER.decode(part);
        } catch (IllegalArgumentException failure) {
            throw new AttestationException(AttestationException.Reason.MALFORMED, failure);
        }
        if (!Objects.equals(part, ENCODER.encodeToString(bytes))) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        return bytes;
    }
}
