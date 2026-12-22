// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.EdECPoint;
import java.security.spec.EdECPublicKeySpec;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;
import java.util.Base64;

/**
 * Verifies the OpenSSH signature ({@code ssh-keygen -Y sign}, the format {@code PROTOCOL.sshsig}) that the release
 * workflow puts on {@code SHA256SUMS} as {@code SHA256SUMS.sig}. The one public key the signature must come from is
 * pinned in this class and is not a setting: an operator, or whoever can write the settings of the web process, cannot
 * give another key, so a forged release cannot name a key of its own and the web process never stages jars that the
 * release key did not vouch for. The same key is pinned in the installers and the host updaters in {@code deploy/}.
 *
 * <p>Only what the release key makes is accepted: an Ed25519 key, the signature namespace {@value #NAMESPACE}, SHA-256 or
 * SHA-512 as the hash of the message, an empty reserved field, and nothing after the signature. Every other input is rejected.
 */
public final class ReleaseSignatureVerifier {

    /** The namespace of the signatures of the release workflow ({@code ssh-keygen -Y sign -n veridger-release}). */
    public static final String NAMESPACE = "veridger-release";

    /** The public key of the release signing key (fingerprint {@code SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk}). */
    public static final String RELEASE_PUBLIC_KEY = "ssh-ed25519 "
            + "AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing";

    private static final String KEY_TYPE = "ssh-ed25519";
    private static final byte[] MAGIC = "SSHSIG".getBytes(StandardCharsets.US_ASCII);
    private static final int SIGNATURE_VERSION = 1;
    private static final int ED25519_KEY_BYTES = 32;
    private static final int ED25519_SIGNATURE_BYTES = 64;
    private static final int MAX_SIGNATURE_BYTES = 16_384;
    private static final String ARMOR_BEGIN = "-----BEGIN SSH SIGNATURE-----";
    private static final String ARMOR_END = "-----END SSH SIGNATURE-----";

    private final byte[] publicKeyBlob;
    private final PublicKey publicKey;

    /** The verifier of the release key. */
    public ReleaseSignatureVerifier() {
        this(RELEASE_PUBLIC_KEY);
    }

    /**
     * A verifier of the given key, in the form of a line of {@code authorized_keys} ({@code ssh-ed25519 <base64> [comment]}).
     * The key of a release is {@link #RELEASE_PUBLIC_KEY}; another key is for tests.
     */
    public ReleaseSignatureVerifier(String authorizedKeyLine) {
        String[] fields = authorizedKeyLine.strip().split("\\s+");
        if (fields.length < 2 || !KEY_TYPE.equals(fields[0])) {
            throw new IllegalArgumentException("the signing key is not an ssh-ed25519 public key");
        }
        this.publicKeyBlob = Base64.getDecoder().decode(fields[1]);
        Reader blob = new Reader(publicKeyBlob);
        String type = text(blob.string(), StandardCharsets.US_ASCII);
        byte[] raw = blob.string();
        if (!KEY_TYPE.equals(type) || raw.length != ED25519_KEY_BYTES || blob.hasMore()) {
            throw new IllegalArgumentException("the signing key is not an ssh-ed25519 public key");
        }
        this.publicKey = decodePoint(raw);
    }

    /**
     * Verifies that {@code armoredSignature} (the text of a {@code .sig} file) is a signature of {@code message} made with the
     * pinned key in the namespace {@value #NAMESPACE}.
     *
     * @throws IOException when the signature is missing, malformed, from another key or namespace, or does not match
     */
    public void verify(byte[] message, byte[] armoredSignature) throws IOException {
        if (armoredSignature.length == 0 || armoredSignature.length > MAX_SIGNATURE_BYTES) {
            throw new IOException("release signature is missing or has an unusable size");
        }
        try {
            check(message, decodeArmor(armoredSignature));
        } catch (IllegalArgumentException | GeneralSecurityException malformed) {
            throw new IOException("release signature is malformed or invalid", malformed);
        }
    }

    private void check(byte[] message, byte[] blob) throws GeneralSecurityException, IOException {
        Reader in = new Reader(blob);
        if (!Arrays.equals(MAGIC, in.fixed(MAGIC.length)) || in.integer() != SIGNATURE_VERSION) {
            throw new IOException("release signature has an unknown magic or version");
        }
        byte[] signer = in.string();
        byte[] namespace = in.string();
        byte[] reserved = in.string();
        String hashAlgorithm = text(in.string(), StandardCharsets.US_ASCII);
        byte[] signature = in.string();
        if (in.hasMore()) {
            throw new IOException("release signature has data after the signature");
        }
        if (reserved.length != 0) {
            throw new IOException("release signature has data in the reserved field");
        }
        if (!MessageDigest.isEqual(publicKeyBlob, signer)) {
            throw new IOException("release signature is not from the release signing key");
        }
        if (!NAMESPACE.equals(text(namespace, StandardCharsets.UTF_8))) {
            throw new IOException("release signature is not in the release namespace");
        }
        MessageDigest digest = MessageDigest.getInstance(jcaName(hashAlgorithm));
        Reader inner = new Reader(signature);
        String type = text(inner.string(), StandardCharsets.US_ASCII);
        byte[] raw = inner.string();
        if (!KEY_TYPE.equals(type) || raw.length != ED25519_SIGNATURE_BYTES || inner.hasMore()) {
            throw new IOException("release signature is not an Ed25519 signature");
        }
        byte[] signed = signedData(namespace, hashAlgorithm, digest.digest(message));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publicKey);
        verifier.update(signed);
        if (!verifier.verify(raw)) {
            throw new IOException("release signature does not match SHA256SUMS");
        }
    }

    private static String text(byte[] bytes, java.nio.charset.Charset charset) {
        return charset.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String jcaName(String hashAlgorithm) throws IOException {
        if ("sha512".equals(hashAlgorithm)) {
            return "SHA-512";
        }
        if ("sha256".equals(hashAlgorithm)) {
            return "SHA-256";
        }
        throw new IOException("release signature uses an unsupported hash");
    }

    /** The data that is signed: the magic and the namespace, the empty reserved field, the hash algorithm and the hash of the message. */
    private static byte[] signedData(byte[] namespace, String hashAlgorithm, byte[] messageHash) {
        byte[] algorithm = hashAlgorithm.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer out = ByteBuffer.allocate(MAGIC.length + 4 * Integer.BYTES + namespace.length + algorithm.length
                + messageHash.length);
        out.put(MAGIC);
        putString(out, namespace);
        putString(out, new byte[0]);
        putString(out, algorithm);
        putString(out, messageHash);
        return out.array();
    }

    private static void putString(ByteBuffer out, byte[] value) {
        out.putInt(value.length).put(value);
    }

    private static byte[] decodeArmor(byte[] armored) {
        String[] lines = text(armored, StandardCharsets.US_ASCII).strip().split("\\R", -1);
        if (lines.length < 3 || !ARMOR_BEGIN.equals(lines[0].strip()) || !ARMOR_END.equals(lines[lines.length - 1].strip())) {
            throw new IllegalArgumentException("not an SSH signature");
        }
        StringBuilder body = new StringBuilder();
        for (int i = 1; i < lines.length - 1; i++) {
            body.append(lines[i].strip());
        }
        return Base64.getDecoder().decode(body.toString());
    }

    /** The point of an Ed25519 public key (RFC 8032): the little-endian y with the parity of x in the top bit. */
    private static PublicKey decodePoint(byte[] raw) {
        byte[] reversed = new byte[raw.length];
        for (int i = 0; i < raw.length; i++) {
            reversed[i] = raw[raw.length - 1 - i];
        }
        boolean xOdd = (reversed[0] & 0x80) != 0;
        reversed[0] &= 0x7f;
        try {
            return KeyFactory.getInstance("Ed25519").generatePublic(
                    new EdECPublicKeySpec(NamedParameterSpec.ED25519, new EdECPoint(xOdd, new BigInteger(1, reversed))));
        } catch (NoSuchAlgorithmException | java.security.spec.InvalidKeySpecException e) {
            throw new IllegalArgumentException("the signing key is not a usable Ed25519 key", e);
        }
    }

    /** Reads the SSH wire types of a signature: a big-endian {@code uint32} and a {@code string} that a {@code uint32} length leads. */
    private record Reader(ByteBuffer in) {

        Reader(byte[] bytes) {
            this(ByteBuffer.wrap(bytes));
        }

        byte[] fixed(int length) {
            if (in.remaining() < length) {
                throw new IllegalArgumentException("truncated");
            }
            byte[] out = new byte[length];
            in.get(out);
            return out;
        }

        int integer() {
            if (in.remaining() < Integer.BYTES) {
                throw new IllegalArgumentException("truncated");
            }
            return in.getInt();
        }

        byte[] string() {
            int length = integer();
            if (length < 0 || length > in.remaining()) {
                throw new IllegalArgumentException("truncated");
            }
            return fixed(length);
        }

        boolean hasMore() {
            return in.hasRemaining();
        }
    }
}
