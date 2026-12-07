// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The value of {@code _hostAttestation}: the claims and the Ed25519 signature over them (RFC 8032, through the JDK
 * {@code Signature} of algorithm "Ed25519").
 *
 * <p>Text form (version 5): {@code ala5.<client version>.<author>.<tool>.<operation key>.<arguments digest>.<issued at>.<key
 * id>.<signature>}. Client version, author, tool and operation key are the UTF-8 bytes of the value in unpadded base64url
 * (so none of them can hold the separator and an empty value is an empty part), the arguments digest is 64 lower-case hex
 * characters, the issued-at time is decimal epoch seconds without leading zeros, the key id is the fingerprint of the host
 * key that signed (64 lower-case hex characters) and the signature is the 64 signature bytes in unpadded base64url. A text
 * is accepted only in exactly that canonical form, so one token has one text; every other text is
 * {@link AttestationException.Reason#MALFORMED}.
 *
 * <p>The client version is the second part on purpose, and every later format keeps it there: a server reads the version of
 * a hook of another major version ({@link #otherGenerationClient}) even when it cannot read the rest of the token, so it can
 * tell the hook to update instead of calling its token malformed. The formats before this one ({@code ala4} and older)
 * carried no version; their hooks are older than {@value #FIRST_VERSIONED_RELEASE}.
 */
public final class AttestationToken {

    /** The prefix that names the format and its version. */
    public static final String PREFIX = "ala5";

    /** The first release whose hook writes this format, the first one that names its version. */
    public static final String FIRST_VERSIONED_RELEASE = "15.0.0";

    /** What a token of a format before this one says about its client: it is older than {@link #FIRST_VERSIONED_RELEASE}. */
    public static final String BEFORE_VERSIONED = "<" + FIRST_VERSIONED_RELEASE;

    /** The longest text that is parsed at all (a real token is far shorter). */
    static final int MAX_LENGTH = 2048;

    private static final int PARTS = 9;
    private static final int GENERATION = 5;
    private static final Pattern OTHER_PREFIX = Pattern.compile("ala(0|[1-9][0-9]{0,8})");
    private static final int SIGNATURE_LENGTH = 64;
    private static final String ALGORITHM = "Ed25519";
    private static final Pattern EPOCH = Pattern.compile("0|[1-9][0-9]{0,14}");
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final AttestationClaims claims;
    private final byte[] signature;

    private AttestationToken(AttestationClaims claims, byte[] signature) {
        this.claims = claims;
        this.signature = signature;
    }

    /** Signs the claims with the private key of the host. */
    public static AttestationToken sign(AttestationClaims claims, PrivateKey key) {
        try {
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(key);
            signer.update(claims.signedBytes());
            return new AttestationToken(claims, signer.sign());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 signature", failure);
        } catch (InvalidKeyException | SignatureException failure) {
            throw new IllegalArgumentException("The key cannot sign an attestation", failure);
        }
    }

    /**
     * Reads the text form.
     *
     * @throws AttestationException with reason {@code MALFORMED} when the text is not a token of this format
     */
    public static AttestationToken parse(String text) {
        if (text == null || text.length() > MAX_LENGTH) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        String[] parts = text.split("\\.", -1);
        if (parts.length != PARTS || !PREFIX.equals(parts[0])) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        String clientVersion = decodeText(parts[1]);
        if (!ProductVersion.isVersion(clientVersion)) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        String author = decodeText(parts[2]);
        String tool = decodeText(parts[3]);
        String operationKey = decodeText(parts[4]);
        if (!ArgumentsDigest.isWellFormed(parts[5])) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        long issuedAt = parseEpoch(parts[6]);
        if (!PublicKeys.isFingerprint(parts[7])) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        byte[] signature = decodeBytes(parts[8]);
        if (signature.length != SIGNATURE_LENGTH) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        return new AttestationToken(new AttestationClaims(author, tool, operationKey, parts[5], issuedAt, parts[7],
                clientVersion), signature);
    }

    /**
     * The client of a text that is meant as a token of another format generation than this one, {@code ala<n>} with
     * {@code n} other than 5: {@link #BEFORE_VERSIONED} for a generation before this one (its hook is older than the first
     * release that named its version), the version in the second part for a later generation (every later format keeps it
     * there). Empty for a text of this generation, for a text that is no token of any generation, and for a later generation
     * whose second part is no version (that text is malformed). Nothing of the text but the version is read.
     */
    public static Optional<String> otherGenerationClient(String text) {
        if (text == null || text.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        String[] parts = text.split("\\.", -1);
        Matcher prefix = OTHER_PREFIX.matcher(parts[0]);
        if (!prefix.matches()) {
            return Optional.empty();
        }
        int generation = Integer.parseInt(prefix.group(1));
        if (generation < GENERATION) {
            return Optional.of(BEFORE_VERSIONED);
        }
        if (generation == GENERATION || parts.length < 2) {
            return Optional.empty();
        }
        try {
            return Optional.of(decodeText(parts[1])).filter(ProductVersion::isVersion);
        } catch (AttestationException notText) {
            return Optional.empty();
        }
    }

    public AttestationClaims claims() {
        return claims;
    }

    /** The text form that {@link #parse} reads back. */
    public String text() {
        return String.join(".", PREFIX, encodeText(claims.clientVersion()), encodeText(claims.author()), encodeText(claims.tool()),
                encodeText(claims.operationKey()), claims.argumentsDigest(), Long.toString(claims.issuedAt()),
                claims.keyId(), ENCODER.encodeToString(signature));
    }

    /**
     * Checks the signature against the public key of the host.
     *
     * @throws AttestationException with reason {@code SIGNATURE_INVALID} when it does not match
     */
    public void verify(PublicKey key) {
        boolean valid;
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(key);
            verifier.update(claims.signedBytes());
            valid = verifier.verify(signature);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 signature", failure);
        } catch (InvalidKeyException | SignatureException failure) {
            throw new AttestationException(AttestationException.Reason.SIGNATURE_INVALID, failure);
        }
        if (!valid) {
            throw new AttestationException(AttestationException.Reason.SIGNATURE_INVALID);
        }
    }

    /** The claims without the signature: a token is proof for a short time and does not belong in a log. */
    @Override
    public String toString() {
        return "AttestationToken[" + claims + "]";
    }

    private static String encodeText(String value) {
        return ENCODER.encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeText(String part) {
        byte[] bytes = decodeBytes(part);
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw new AttestationException(AttestationException.Reason.MALFORMED, failure);
        }
    }

    private static byte[] decodeBytes(String part) {
        byte[] bytes;
        try {
            bytes = DECODER.decode(part);
        } catch (IllegalArgumentException failure) {
            throw new AttestationException(AttestationException.Reason.MALFORMED, failure);
        }
        // only the canonical text of the bytes is a token: no padding, no stray trailing bits
        if (!Objects.equals(part, ENCODER.encodeToString(bytes))) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        return bytes;
    }

    private static long parseEpoch(String part) {
        if (!EPOCH.matcher(part).matches()) {
            throw new AttestationException(AttestationException.Reason.MALFORMED);
        }
        return Long.parseLong(part);
    }
}
