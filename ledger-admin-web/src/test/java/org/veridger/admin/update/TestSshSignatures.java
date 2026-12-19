// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.EdECPublicKey;
import java.util.Base64;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

/**
 * Makes OpenSSH signatures ({@code PROTOCOL.sshsig}) with a key of the test, for the tests of the release signature.
 * The real vectors, made by {@code ssh-keygen -Y sign}, are the resources of {@code ReleaseSignatureVerifierTest}; this
 * class makes the many variants of a signature (another key, another namespace, a wrong field) that the tests refuse.
 */
public final class TestSshSignatures {

    private TestSshSignatures() {
    }

    /** A new Ed25519 key pair. */
    public static KeyPair newKey() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The checksum verifier of the application whose signature check trusts {@code key} instead of the pinned release key,
     * because the private release key is not in any test. Everything else (the release line, the manifest, the SHA-256 of
     * the artifacts) is the real code; the signature is checked for real too, with a {@link ReleaseSignatureVerifier} of
     * the key of the test.
     */
    public static ChecksumVerifier checksumsTrusting(KeyPair key) {
        ReleaseSignatureVerifier trusted = new ReleaseSignatureVerifier(authorizedKey(key));
        ChecksumVerifier checksums = Mockito.spy(new ChecksumVerifier());
        try {
            Mockito.doAnswer(call -> {
                trusted.verify(call.getArgument(0), call.getArgument(1));
                return null;
            }).when(checksums).verifyManifestSignature(ArgumentMatchers.any(), ArgumentMatchers.any());
        } catch (IOException notThrownWhileStubbing) {
            throw new UncheckedIOException(notThrownWhileStubbing);
        }
        return checksums;
    }

    /** The public key as a line of {@code authorized_keys}. */
    public static String authorizedKey(KeyPair key) {
        return "ssh-ed25519 " + Base64.getEncoder().encodeToString(publicBlob(key)) + " test-key";
    }

    /** The signature file of {@code message}: the namespace of the release and SHA-512, as {@code ssh-keygen -Y sign} makes it. */
    public static byte[] sign(KeyPair key, byte[] message) {
        return sign(key, ReleaseSignatureVerifier.NAMESPACE, "sha512", message);
    }

    /** The signature file of {@code message} in the given namespace with the given hash algorithm. */
    public static byte[] sign(KeyPair key, String namespace, String hashAlgorithm, byte[] message) {
        return armor(blob("SSHSIG", 1, publicBlob(key), namespace, hashAlgorithm, "ssh-ed25519",
                rawSignature(key, namespace, hashAlgorithm, message), new byte[0]));
    }

    /** The raw Ed25519 signature over the data that PROTOCOL.sshsig defines. */
    public static byte[] rawSignature(KeyPair key, String namespace, String hashAlgorithm, byte[] message) {
        try {
            String jca = "sha512".equals(hashAlgorithm) ? "SHA-512" : "SHA-256";
            byte[] hash = MessageDigest.getInstance(jca).digest(message);
            ByteArrayOutputStream signed = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(signed);
            out.write("SSHSIG".getBytes(StandardCharsets.US_ASCII));
            string(out, namespace.getBytes(StandardCharsets.UTF_8));
            string(out, new byte[0]);
            string(out, hashAlgorithm.getBytes(StandardCharsets.US_ASCII));
            string(out, hash);
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(key.getPrivate());
            signature.update(signed.toByteArray());
            return signature.sign();
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The binary signature blob with every field given, so that a test can make any field wrong. */
    public static byte[] blob(String magic, int version, byte[] signer, String namespace, String hashAlgorithm,
            String signatureType, byte[] rawSignature, byte[] trailing) {
        try {
            ByteArrayOutputStream inner = new ByteArrayOutputStream();
            DataOutputStream signatureFields = new DataOutputStream(inner);
            string(signatureFields, signatureType.getBytes(StandardCharsets.US_ASCII));
            string(signatureFields, rawSignature);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.write(magic.getBytes(StandardCharsets.US_ASCII));
            out.writeInt(version);
            string(out, signer);
            string(out, namespace.getBytes(StandardCharsets.UTF_8));
            string(out, new byte[0]);
            string(out, hashAlgorithm.getBytes(StandardCharsets.US_ASCII));
            string(out, inner.toByteArray());
            out.write(trailing);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The text of a {@code .sig} file around a blob. */
    public static byte[] armor(byte[] blob) {
        String body = Base64.getEncoder().encodeToString(blob);
        StringBuilder text = new StringBuilder("-----BEGIN SSH SIGNATURE-----\n");
        for (int i = 0; i < body.length(); i += 70) {
            text.append(body, i, Math.min(body.length(), i + 70)).append('\n');
        }
        return text.append("-----END SSH SIGNATURE-----\n").toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** The wire form of a public key: {@code string "ssh-ed25519"} and {@code string key}. */
    public static byte[] publicBlob(KeyPair key) {
        EdECPublicKey publicKey = (EdECPublicKey) key.getPublic();
        byte[] y = publicKey.getPoint().getY().toByteArray();
        byte[] raw = new byte[32];
        for (int i = 0; i < y.length && i < 32; i++) {
            raw[i] = y[y.length - 1 - i];
        }
        if (publicKey.getPoint().isXOdd()) {
            raw[31] |= (byte) 0x80;
        }
        return publicBlobOf(raw);
    }

    /** The wire form of a public key with the given key bytes, of any length (a test makes a wrong length). */
    public static byte[] publicBlobOf(byte[] raw) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            string(out, "ssh-ed25519".getBytes(StandardCharsets.US_ASCII));
            string(out, raw);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void string(DataOutputStream out, byte[] value) throws IOException {
        out.writeInt(value.length);
        out.write(value);
    }
}
