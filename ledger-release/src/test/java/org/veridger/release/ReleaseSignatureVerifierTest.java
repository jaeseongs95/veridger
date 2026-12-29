// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.interfaces.EdECPublicKey;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The release signature of {@code SHA256SUMS}. The vectors in the resources of {@code sshsig/} are made by OpenSSH; the public
 * keys that the first two commands write are the resources {@code signer.pub} and {@code other-signer.pub}, and each comment
 * names the resource that the other commands write:
 * <pre>
 * ssh-keygen -t ed25519 -N "" -C veridger-test-a -f keyA
 * ssh-keygen -t ed25519 -N "" -C veridger-test-b -f keyB
 * ssh-keygen -Y sign -f keyA -n veridger-release SHA256SUMS       # valid-sha512.sig
 * ssh-keygen -Y sign -f keyA -n veridger-release -O hashalg=sha256 SHA256SUMS   # valid-sha256.sig
 * ssh-keygen -Y sign -f keyB -n veridger-release SHA256SUMS       # other-key.sig
 * ssh-keygen -Y sign -f keyA -n other-namespace SHA256SUMS        # other-namespace.sig
 * </pre>
 * The private keys were not kept. The variants of a field that no OpenSSH release would make come from {@link TestSshSignatures}.
 */
@VeridgerKind("UNIT")
class ReleaseSignatureVerifierTest {

    private static final String DIRECTORY = "/org/veridger/release/sshsig/";

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = ReleaseSignatureVerifierTest.class.getResourceAsStream(DIRECTORY + name)) {
            assertThat(in).as(name).isNotNull();
            return in.readAllBytes();
        }
    }

    private static String ascii(byte[] bytes) {
        return StandardCharsets.US_ASCII.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }

    private static ReleaseSignatureVerifier verifierOfTestKey() throws IOException {
        return new ReleaseSignatureVerifier(ascii(resource("signer.pub")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7117")
    @Test
    @DisplayName("SIG-01 a signature that ssh-keygen made with the pinned key, in the release namespace, verifies (SHA-512 and SHA-256)")
    void sig01_signaturesOfOpenSshVerify() throws IOException {
        byte[] sums = resource("SHA256SUMS");
        ReleaseSignatureVerifier verifier = verifierOfTestKey();
        byte[] sha512 = resource("valid-sha512.sig");
        byte[] sha256 = resource("valid-sha256.sig");
        assertThatCode(() -> verifier.verify(sums, sha512)).doesNotThrowAnyException();
        assertThatCode(() -> verifier.verify(sums, sha256)).doesNotThrowAnyException();
        // the file of another platform may end its lines with CR LF and carry a blank line after the end marker
        byte[] crlf = (ascii(sha512).replace("\n", "\r\n") + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        assertThatCode(() -> verifier.verify(sums, crlf)).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7118")
    @Test
    @DisplayName("SIG-02 a manifest that changed by one byte, or that lost its end of line, is refused")
    void sig02_changedManifestIsRefused() throws IOException {
        byte[] sums = resource("SHA256SUMS");
        byte[] changed = sums.clone();
        changed[0] = (byte) (changed[0] == '1' ? '2' : '1');
        byte[] withoutLastNewline = Arrays.copyOf(sums, sums.length - 1);
        byte[] withCr = ascii(sums).replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII);
        ReleaseSignatureVerifier verifier = verifierOfTestKey();
        byte[] signature = resource("valid-sha512.sig");
        for (byte[] manifest : new byte[][] { changed, withoutLastNewline, withCr, new byte[0] }) {
            assertThatThrownBy(() -> verifier.verify(manifest, signature))
                    .isInstanceOf(IOException.class).hasMessage("release signature does not match SHA256SUMS");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7119")
    @Test
    @DisplayName("SIG-03 a signature of another key or of another namespace is refused, although it is a valid signature of the manifest")
    void sig03_anotherKeyOrNamespaceIsRefused() throws IOException {
        byte[] sums = resource("SHA256SUMS");
        ReleaseSignatureVerifier verifier = verifierOfTestKey();
        byte[] otherKey = resource("other-key.sig");
        byte[] otherNamespace = resource("other-namespace.sig");
        byte[] validSignature = resource("valid-sha512.sig");
        assertThatThrownBy(() -> verifier.verify(sums, otherKey))
                .isInstanceOf(IOException.class).hasMessage("release signature is not from the release signing key");
        assertThatThrownBy(() -> verifier.verify(sums, otherNamespace))
                .isInstanceOf(IOException.class).hasMessage("release signature is not in the release namespace");
        // the signature of the other key verifies for the other key: the refusal is the pinned key, not a broken vector
        ReleaseSignatureVerifier other = new ReleaseSignatureVerifier(
                ascii(resource("other-signer.pub")));
        assertThatCode(() -> other.verify(sums, otherKey)).doesNotThrowAnyException();
        // and no vector of the test keys is a signature of the release key
        ReleaseSignatureVerifier release = new ReleaseSignatureVerifier(ReleaseSignatureVerifier.RELEASE_PUBLIC_KEY);
        assertThatThrownBy(() -> release.verify(sums, validSignature)).isInstanceOf(IOException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7120")
    @Test
    @DisplayName("SIG-04 a missing, empty, oversized or unarmored signature file is refused")
    void sig04_missingOrMalformedFileIsRefused() throws IOException {
        byte[] sums = resource("SHA256SUMS");
        String valid = ascii(resource("valid-sha512.sig"));
        ReleaseSignatureVerifier verifier = verifierOfTestKey();
        assertThatThrownBy(() -> verifier.verify(sums, new byte[0])).isInstanceOf(IOException.class).hasMessageContaining("missing");
        assertThatThrownBy(() -> verifier.verify(sums, new byte[16_385])).isInstanceOf(IOException.class)
                .hasMessageContaining("size");
        for (String text : new String[] {
            "not a signature", valid.replace("-----BEGIN SSH SIGNATURE-----", ""),
            valid.replace("-----END SSH SIGNATURE-----", ""), valid.replace("U1NIU0lH", "!!!!!!!!"),
            "-----BEGIN SSH SIGNATURE-----\n-----END SSH SIGNATURE-----\n", valid.substring(0, valid.length() / 2) }) {
            assertThatThrownBy(() -> verifier.verify(sums, text.getBytes(StandardCharsets.US_ASCII)))
                    .as(text).isInstanceOf(IOException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7121")
    @Test
    @DisplayName("SIG-05 a signature whose key, namespace or hash field is wrong, or that has data after it, is refused (made with a test key)")
    void sig05_wrongFieldsAreRefused() {
        KeyPair key = TestSshSignatures.newKey();
        ReleaseSignatureVerifier verifier = new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(key));
        byte[] message = "manifest".getBytes(StandardCharsets.US_ASCII);
        byte[] signer = TestSshSignatures.publicBlob(key);
        String ns = ReleaseSignatureVerifier.NAMESPACE;
        byte[] raw = TestSshSignatures.rawSignature(key, ns, "sha512", message);

        assertThatCode(() -> verifier.verify(message, TestSshSignatures.sign(key, message))).doesNotThrowAnyException();
        assertThatCode(() -> verifier.verify(message, TestSshSignatures.sign(key, ns, "sha256", message)))
                .doesNotThrowAnyException();

        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIX", 1, signer, ns, "sha512", "ssh-ed25519", raw,
                new byte[0]), "has an unknown magic or version");
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 2, signer, ns, "sha512", "ssh-ed25519", raw,
                new byte[0]), "has an unknown magic or version");
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, ns, "sha512", "ssh-ed25519", raw,
                new byte[] { 0 }), "has data after the signature");
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, ns, new byte[] { 1 }, "sha512",
                "ssh-ed25519", raw, new byte[0]), "has data in the reserved field");
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, ns, "sha1", "ssh-ed25519",
                TestSshSignatures.rawSignature(key, ns, "sha256", message), new byte[0]), "uses an unsupported hash");
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, ns, "sha512", "ssh-rsa", raw,
                new byte[0]), "is not an Ed25519 signature");
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, ns, "sha512", "ssh-ed25519",
                Arrays.copyOf(raw, 63), new byte[0]), "is not an Ed25519 signature");
        // the hash field names SHA-256 but the signature is over SHA-512: the signed data differs
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, ns, "sha256", "ssh-ed25519", raw,
                new byte[0]), "does not match SHA256SUMS");
        // the namespace of the blob is changed after signing: the key signed another namespace
        assertRefused(verifier, message, TestSshSignatures.blob("SSHSIG", 1, signer, "veridger-release-x", "sha512",
                "ssh-ed25519", raw, new byte[0]), "is not in the release namespace");
        // a signature that another key made for the same message is refused for the pinned key
        KeyPair stranger = TestSshSignatures.newKey();
        assertThatThrownBy(() -> verifier.verify(message, TestSshSignatures.sign(stranger, message)))
                .hasMessage("release signature is not from the release signing key");
        // a blob that ends in the middle of a field, and a length that runs past the end
        byte[] whole = TestSshSignatures.blob("SSHSIG", 1, signer, ns, "sha512", "ssh-ed25519", raw, new byte[0]);
        assertThatThrownBy(() -> verifier.verify(message, TestSshSignatures.armor(Arrays.copyOf(whole, whole.length - 5))))
                .isInstanceOf(IOException.class);
        byte[] negative = whole.clone();
        negative[10] = (byte) 0xFF;
        assertThatThrownBy(() -> verifier.verify(message, TestSshSignatures.armor(negative))).isInstanceOf(IOException.class);
    }

    private static void assertRefused(ReleaseSignatureVerifier verifier, byte[] message, byte[] blob, String reason) {
        assertThatThrownBy(() -> verifier.verify(message, TestSshSignatures.armor(blob))).isInstanceOf(IOException.class)
                .hasMessage("release signature " + reason);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7122")
    @Test
    @DisplayName("SIG-06 the pinned key is the release key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk) and only an ssh-ed25519 key is accepted as a key")
    void sig06_pinnedKeyAndKeyFormat() throws Exception {
        String[] fields = ReleaseSignatureVerifier.RELEASE_PUBLIC_KEY.split(" ");
        byte[] blob = Base64.getDecoder().decode(fields[1]);
        String fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(blob));
        assertThat(fingerprint).isEqualTo("SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk");
        assertThat(ReleaseSignatureVerifier.NAMESPACE).isEqualTo("veridger-release");

        assertThatThrownBy(() -> new ReleaseSignatureVerifier("")).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the signing key is not an ssh-ed25519 public key");
        assertThatThrownBy(() -> new ReleaseSignatureVerifier("ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQ"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("the signing key is not an ssh-ed25519 public key");
        // the type field says ed25519 but the blob is of another type, is short, or has data after the key
        byte[] other = TestSshSignatures.publicBlob(TestSshSignatures.newKey());
        byte[] otherType = other.clone();
        otherType[4 + 4] = 'x';
        for (byte[] bad : new byte[][] { otherType, Arrays.copyOf(other, other.length - 1),
            Arrays.copyOf(other, other.length + 1) }) {
            assertThatThrownBy(() -> new ReleaseSignatureVerifier("ssh-ed25519 " + Base64.getEncoder().encodeToString(bad)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageMatching("the signing key is not an ssh-ed25519 public key|truncated");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7123")
    @Test
    @DisplayName("SIG-07 keys of both parities of x (the sign bit of the encoded point) verify")
    void sig07_bothPointParities() {
        byte[] message = "m".getBytes(StandardCharsets.US_ASCII);
        boolean odd = false;
        boolean even = false;
        for (int i = 0; i < 64 && !(odd && even); i++) {
            KeyPair key = TestSshSignatures.newKey();
            boolean isOdd = ((EdECPublicKey) key.getPublic()).getPoint().isXOdd();
            odd |= isOdd;
            even |= !isOdd;
            ReleaseSignatureVerifier verifier = new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(key));
            assertThatCode(() -> verifier.verify(message, TestSshSignatures.sign(key, message))).doesNotThrowAnyException();
        }
        assertThat(odd && even).as("keys of both parities were tried").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7124")
    @Test
    @DisplayName("SIG-08 an armor with blank lines and indented lines still verifies; a space inside a line, a length of 0x7FFFFFFF, and a key of 31 or 33 bytes are refused")
    void sig08_armorLengthAndKeyEdges() throws Exception {
        byte[] sums = resource("SHA256SUMS");
        String valid = ascii(resource("valid-sha512.sig"));
        String[] lines = valid.strip().split("\\R");
        String spaced = String.join("\n", lines[0], "", "   " + lines[1], lines[2] + "   ", "", lines[3], lines[4], lines[5])
                + "\n\n";
        ReleaseSignatureVerifier testKey = verifierOfTestKey();
        byte[] spacedBytes = spaced.getBytes(StandardCharsets.US_ASCII);
        assertThatCode(() -> testKey.verify(sums, spacedBytes)).doesNotThrowAnyException();
        byte[] inner = valid.replaceFirst("(?m)^(.{10})", "$1 ").getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> testKey.verify(sums, inner))
                .isInstanceOf(IOException.class);

        KeyPair key = TestSshSignatures.newKey();
        ReleaseSignatureVerifier verifier = new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(key));
        byte[] message = "m".getBytes(StandardCharsets.US_ASCII);
        byte[] blob = TestSshSignatures.blob("SSHSIG", 1, TestSshSignatures.publicBlob(key), ReleaseSignatureVerifier.NAMESPACE,
                "sha512", "ssh-ed25519", TestSshSignatures.rawSignature(key, ReleaseSignatureVerifier.NAMESPACE, "sha512", message),
                new byte[0]);
        // the length of the signer string (after the magic and the version) is 0x7FFFFFFF, far past the end
        byte[] huge = blob.clone();
        huge[10] = 0x7F;
        huge[11] = (byte) 0xFF;
        huge[12] = (byte) 0xFF;
        huge[13] = (byte) 0xFF;
        assertThatThrownBy(() -> verifier.verify(message, TestSshSignatures.armor(huge))).isInstanceOf(IOException.class);

        for (int length : new int[] { 31, 33 }) {
            String line = "ssh-ed25519 " + Base64.getEncoder().encodeToString(TestSshSignatures.publicBlobOf(new byte[length]));
            assertThatThrownBy(() -> new ReleaseSignatureVerifier(line)).as("key of %d bytes", length)
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("the signing key is not an ssh-ed25519 public key");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7125")
    @Test
    @DisplayName("SIG-09 the first line of the signed manifest binds it to one release: the expected tag passes (also with CR LF), another tag, no line, a changed line and a missing manifest are refused")
    void sig09_manifestNamesItsRelease() {
        ChecksumVerifier checksums = new ChecksumVerifier();
        assertThatCode(() -> checksums.verifyManifestRelease("# veridger-release v11.0.0\nabc\n", "v11.0.0"))
                .doesNotThrowAnyException();
        assertThatCode(() -> checksums.verifyManifestRelease("# veridger-release v11.0.0\r\nabc\r\n", "v11.0.0"))
                .doesNotThrowAnyException();
        for (String manifest : new String[] { "# veridger-release v11.0.1\nabc\n", "abc\n# veridger-release v11.0.0\n", "",
            "#veridger-release v11.0.0\n", "# veridger-release v11.0.0 \n", "# veridger-release v11.0.00\n" }) {
            assertThatThrownBy(() -> checksums.verifyManifestRelease(manifest, "v11.0.0")).as(manifest)
                    .isInstanceOf(IOException.class).hasMessageContaining("v11.0.0");
        }
        assertThat(checksums.parseManifest("# veridger-release v11.0.0\n" + "a".repeat(64) + "  x.jar\n")).containsOnlyKeys("x.jar");
    }
}
