// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Pure JDK Ed25519 JSON Web Signature (RFC 8032 / RFC 8037 {@code EdDSA}) compact serialization primitive.
 *
 * <p>Operates strictly on raw UTF-8 header and payload bytes without any JSON library dependency so that
 * {@code ledger-attestation} stays pure JDK ({@code ATT-020}). Callers verify the cryptographic signature via
 * {@link #verify(String, KeyLookup)} before trusting or parsing payload bytes.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Ed25519Jws {

    /** Maximum accepted compact JWS string length. */
    public static final int MAX_COMPACT_LENGTH = 4096;

    private static final String ALGORITHM = "Ed25519";
    private static final int SIGNATURE_BYTES = 64;
    /** RFC 8410 X.509 SubjectPublicKeyInfo DER header for Ed25519 (OID 1.3.101.112). */
    private static final byte[] X509_ED25519_PREFIX = {
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };
    private static final int RAW_PUBLIC_KEY_BYTES = 32;

    /**
     * Resolves a verifying {@link PublicKey} from the unverified header bytes (for example by {@code kid}). This class
     * holds no JSON parser, so the lookup is where the caller applies its header policy: it returns {@code null} for a
     * header it does not accept, such as one with a {@code crit} member it does not understand (RFC 7515 section
     * 4.1.11) or one that names its own key ({@code jku}, {@code jwk}); a key is never taken from the token.
     */
    @FunctionalInterface
    public interface KeyLookup {

        /** Returns the public key to verify against, or {@code null} when unknown, retired or the header is refused. */
        @Nullable PublicKey resolve(byte[] headerBytes);
    }

    /** Verified compact JWS header and payload bytes after Ed25519 signature verification succeeded. */
    public record Verified(byte[] headerBytes, byte[] payloadBytes) {

        public Verified {
            headerBytes = headerBytes.clone();
            payloadBytes = payloadBytes.clone();
        }

        @Override
        public byte[] headerBytes() {
            return headerBytes.clone();
        }

        @Override
        public byte[] payloadBytes() {
            return payloadBytes.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Verified that
                    && Arrays.equals(headerBytes, that.headerBytes)
                    && Arrays.equals(payloadBytes, that.payloadBytes);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(headerBytes) + Arrays.hashCode(payloadBytes);
        }

        @Override
        public String toString() {
            return "Verified[headerBytes=" + headerBytes.length + "B, payloadBytes=" + payloadBytes.length + "B]";
        }
    }

    /** Generates a new Ed25519 key pair. */
    public static KeyPair generateKeyPair() {
        try {
            return KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 key pair generator", failure);
        }
    }

    /** Quick structural check whether a bearer token string has compact three-part JWS form ({@code a.b.c}). */
    public static boolean looksLikeCompactJws(@Nullable String token) {
        if (token == null || token.isEmpty() || token.length() > MAX_COMPACT_LENGTH) {
            return false;
        }
        int first = token.indexOf('.');
        if (first <= 0) {
            return false;
        }
        int second = token.indexOf('.', first + 1);
        if (second <= first + 1 || second >= token.length() - 1) {
            return false;
        }
        return token.indexOf('.', second + 1) < 0;
    }

    /** Signs {@code headerJson} and {@code payloadJson} into a canonical unpadded compact JWS string. */
    public static String sign(byte[] headerJson, byte[] payloadJson, PrivateKey privateKey) {
        Objects.requireNonNull(headerJson, "headerJson");
        Objects.requireNonNull(payloadJson, "payloadJson");
        Objects.requireNonNull(privateKey, "privateKey");
        String signingInput = Ed25519.encode(headerJson) + "." + Ed25519.encode(payloadJson);
        byte[] signatureBytes = Ed25519.sign(signingInput.getBytes(StandardCharsets.US_ASCII), privateKey);
        return signingInput + "." + Ed25519.encode(signatureBytes);
    }

    /**
     * Parses and verifies a compact JWS string. Rejects padded or non-canonical base64url segments, wrong signature
     * lengths, unknown keys, keys that are not Ed25519 public keys, and invalid Ed25519 signatures.
     *
     * @throws AttestationException {@code MALFORMED} when the text is no canonical compact JWS, {@code SIGNATURE_INVALID} when
     *     the lookup knows no key for the header or the signature does not match, {@code KEY_INVALID} when the key the lookup
     *     gives is no Ed25519 public key
     */
    public static Verified verify(String compact, KeyLookup keys) {
        Objects.requireNonNull(keys, "keys");
        if (!looksLikeCompactJws(compact)) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        int first = compact.indexOf('.');
        int second = compact.indexOf('.', first + 1);
        String headerSegment = compact.substring(0, first);
        String payloadSegment = compact.substring(first + 1, second);
        String signatureSegment = compact.substring(second + 1);

        byte[] headerBytes = decodeSegment(headerSegment);
        byte[] payloadBytes = decodeSegment(payloadSegment);
        byte[] signatureBytes = decodeSegment(signatureSegment);
        if (signatureBytes.length != SIGNATURE_BYTES) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }

        PublicKey key = keys.resolve(headerBytes);
        if (key == null) {
            throw new AttestationException(AttestationException.Reason.SIGNATURE_INVALID);
        }
        byte[] signingInput = compact.substring(0, second).getBytes(StandardCharsets.US_ASCII);
        Ed25519.verify(signingInput, signatureBytes, key);
        return new Verified(headerBytes, payloadBytes);
    }

    /** Encodes a PKCS#8 Ed25519 private key as standard base64. */
    public static String encodePrivateKey(PrivateKey key) {
        Objects.requireNonNull(key, "key");
        byte[] encoded = key.getEncoded();
        if (encoded == null || encoded.length == 0) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID);
        }
        try {
            return Base64.getEncoder().encodeToString(encoded);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    /**
     * Decodes a canonical PKCS#8 Ed25519 private key from exactly the text that {@link #encodePrivateKey} writes: white space
     * around it is refused as well (the 48 bytes of such a key fill their base64 text, so one key has one text). A caller that
     * reads the key from a line of a file takes the text out of the line itself.
     *
     * @throws AttestationException {@code KEY_INVALID} otherwise
     */
    public static PrivateKey decodePrivateKey(@Nullable String base64) {
        if (base64 == null) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID);
        }
        byte[] der = null;
        try {
            der = Base64.getDecoder().decode(base64);
            PrivateKey key = KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(der));
            byte[] reencoded = key.getEncoded();
            try {
                if (!Arrays.equals(reencoded, der)) {
                    throw new AttestationException(AttestationException.Reason.KEY_INVALID);
                }
            } finally {
                if (reencoded != null) {
                    Arrays.fill(reencoded, (byte) 0);
                }
            }
            return key;
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 key factory", failure);
        } catch (IllegalArgumentException | InvalidKeySpecException failure) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID, failure);
        } finally {
            if (der != null) {
                Arrays.fill(der, (byte) 0);
            }
        }
    }

    /**
     * Checks that {@code privateKey} and {@code publicKey} are one Ed25519 pair (a fixed message signed with the first verifies
     * with the second), for a key file that holds both and is read back.
     *
     * @throws AttestationException {@code KEY_INVALID} when either is no Ed25519 key or the two do not belong together
     */
    public static void requirePair(PrivateKey privateKey, PublicKey publicKey) {
        Ed25519.requirePair(Objects.requireNonNull(privateKey, "privateKey"), Objects.requireNonNull(publicKey, "publicKey"));
    }

    /**
     * Extracts the raw 32-byte RFC 8037 {@code x} coordinate in unpadded base64url from a canonical Ed25519
     * {@link PublicKey} for OKP JWKS publication ({@code kty: "OKP", crv: "Ed25519"}).
     */
    public static String jwkThumbprintX(PublicKey key) {
        Objects.requireNonNull(key, "key");
        if (!(key instanceof EdECPublicKey edKey)
                || edKey.getParams() == null
                || !ALGORITHM.equalsIgnoreCase(edKey.getParams().getName())) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID);
        }
        byte[] spki = key.getEncoded();
        if (spki == null
                || spki.length != X509_ED25519_PREFIX.length + RAW_PUBLIC_KEY_BYTES
                || !Arrays.equals(spki, 0, X509_ED25519_PREFIX.length,
                        X509_ED25519_PREFIX, 0, X509_ED25519_PREFIX.length)) {
            throw new AttestationException(AttestationException.Reason.KEY_INVALID);
        }
        byte[] raw = Arrays.copyOfRange(spki, X509_ED25519_PREFIX.length, spki.length);
        return Ed25519.encode(raw);
    }

    /** Computes the 32-character lowercase hex key identifier (first 128 bits of the public key SHA-256 fingerprint). */
    public static String keyIdOf(PublicKey key) {
        return PublicKeys.fingerprint(Objects.requireNonNull(key, "key")).substring(0, 32);
    }

    /** A segment of a compact JWS: never empty, and the canonical base64url text of its bytes ({@link Ed25519#decodeCanonical}). */
    private static byte[] decodeSegment(String segment) {
        if (segment.isEmpty()) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        return Ed25519.decodeCanonical(segment);
    }
}
