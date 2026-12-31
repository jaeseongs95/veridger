// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.PublicKeys;
import org.veridger.hook.keys.HostKeyException.Reason;

/**
 * HK-044 (file format part): what {@link HostKeyFile} writes and reads, without a file system. The key store tests of
 * HK-024 to HK-040 cover the same behavior through real files; this class pins each refusal reason of the format. The key
 * file belongs to a server of the PC account: there is no author in its name or its content.
 */
@VeridgerKind("UNIT")
class HostKeyFileTest {

    private static final String SERVER = "ledger";
    private static final HostKeyFile FILE = new HostKeyFile(SERVER);

    private static String text(byte[] content) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(content)).toString();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String base64(byte[] value) {
        return Base64.getEncoder().encodeToString(value);
    }

    /** The SHA-256 of the server name of these tests, in hex. */
    private static String serverDigest() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(SERVER)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String content(String privateKey, String publicKey) {
        return "server=" + SERVER + "\nprivate-key=" + privateKey + "\npublic-key=" + publicKey + "\n";
    }

    /** The refusal of an action that must be refused by the key file format. */
    private static HostKeyException refusal(Runnable action) {
        try {
            action.run();
        } catch (HostKeyException refused) {
            return refused;
        }
        throw new AssertionError("the key file was accepted");
    }

    private static Reason parseReason(byte[] content) {
        return refusal(() -> FILE.parse(content)).reason();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1906")
    @Test
    @DisplayName("HK-044 the file name is the lower-case hex SHA-256 of the server plus .key: one file per server, whatever the author")
    void fileName() {
        assertThat(FILE.fileName()).isEqualTo(serverDigest() + ".key").matches("[0-9a-f]{64}\\.key");
        assertThat(new HostKeyFile("other").fileName()).isNotEqualTo(FILE.fileName());
        assertThat(new HostKeyFile(SERVER).fileName()).isEqualTo(FILE.fileName());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1911")
    @Test
    @DisplayName("HK-044 the content is three UTF-8 lines in this order: server=, private-key= (PKCS#8 base64), public-key= (X.509 base64)")
    void encodedContent() {
        KeyPair pair = FILE.newKeyPair();
        String[] lines = text(FILE.encode(pair)).split("\n", -1);
        assertThat(lines).hasSize(4);
        assertThat(lines[0]).isEqualTo("server=" + SERVER);
        assertThat(lines[1]).isEqualTo("private-key=" + base64(pair.getPrivate().getEncoded()));
        assertThat(lines[2]).isEqualTo("public-key=" + base64(pair.getPublic().getEncoded()));
        assertThat(lines[3]).as("ends with a line feed").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1903")
    @Test
    @DisplayName("encode zeroes the intermediate PKCS#8 private-key DER buffer on both normal return and failure")
    void encodeZeroesPrivateKeyDerBuffer() {
        KeyPair pair = FILE.newKeyPair();
        byte[] trackedDer = pair.getPrivate().getEncoded();
        assertThat(trackedDer).isNotEmpty().containsAnyOf((byte) 0x30);
        java.security.PrivateKey trackingPrivate = new java.security.PrivateKey() {
            @Override
            public String getAlgorithm() {
                return pair.getPrivate().getAlgorithm();
            }

            @Override
            public String getFormat() {
                return pair.getPrivate().getFormat();
            }

            @Override
            public byte[] getEncoded() {
                return trackedDer;
            }
        };

        byte[] encoded = FILE.encode(new KeyPair(pair.getPublic(), trackingPrivate));
        assertThat(encoded).isNotEmpty();
        assertThat(trackedDer).containsOnly((byte) 0);

        byte[] failureDer = pair.getPrivate().getEncoded();
        java.security.PrivateKey failingPrivate = new java.security.PrivateKey() {
            @Override
            public String getAlgorithm() {
                return pair.getPrivate().getAlgorithm();
            }

            @Override
            public String getFormat() {
                return pair.getPrivate().getFormat();
            }

            @Override
            public byte[] getEncoded() {
                return failureDer;
            }
        };
        java.security.PublicKey throwingPublic = new java.security.PublicKey() {
            @Override
            public String getAlgorithm() {
                return "Ed25519";
            }

            @Override
            public String getFormat() {
                return "X.509";
            }

            @Override
            public byte[] getEncoded() {
                throw new IllegalStateException("public key encoding failed");
            }
        };
        assertThatThrownBy(() -> FILE.encode(new KeyPair(throwingPublic, failingPrivate)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(failureDer).containsOnly((byte) 0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1909")
    @Test
    @DisplayName("HK-044 encode then parse gives the same key: same public key and server, the same fingerprint as the key id of its tokens")
    void roundTrip() {
        KeyPair pair = FILE.newKeyPair();
        HostKey key = FILE.parse(FILE.encode(pair));
        assertThat(key.server()).isEqualTo(SERVER);
        assertThat(PublicKeys.encode(key.publicKey())).isEqualTo(PublicKeys.encode(pair.getPublic()));
        assertThat(PublicKeys.encode(FILE.key(pair).publicKey())).isEqualTo(PublicKeys.encode(pair.getPublic()));
        assertThat(key.keyId()).isEqualTo(PublicKeys.fingerprint(pair.getPublic()));
        assertThat(key.info().server()).isEqualTo(SERVER);
        assertThat(key.info().publicKey()).isEqualTo(PublicKeys.encode(pair.getPublic()));
        assertThat(key.info().fingerprint()).isEqualTo(key.keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1907")
    @Test
    @DisplayName("HK-044 a key signs an attestation for an author of any session with its key id in the claims, and only its public key verifies it")
    void keySignsAndNamesItself() {
        HostKey key = FILE.key(FILE.newKeyPair());
        HostKey other = FILE.key(FILE.newKeyPair());
        String digest = "0".repeat(64);
        AttestationToken token = key.sign("claude:s-1", "ledger_issue_save", "k-1", digest, 1_794_387_600L);
        assertThat(token.claims().author()).isEqualTo("claude:s-1");
        assertThat(token.claims().keyId()).isEqualTo(key.keyId());
        token.verify(key.publicKey());
        assertThatThrownBy(() -> token.verify(other.publicKey())).isInstanceOf(org.veridger.attestation.AttestationException.class);
        // another session of the same host key: the same key id, the same public key
        assertThat(key.sign("gemini:s-2", "ledger_issue_save", "k-2", digest, 1_794_387_601L).claims().keyId())
                .isEqualTo(token.claims().keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1904")
    @Test
    @DisplayName("HK-044 a server that is empty or holds a line break is SERVER_INVALID, before any file is touched")
    void serverInvalid() {
        for (String bad : new String[] {"", "a\nb", "a\rb"}) {
            assertThat(refusal(() -> new HostKeyFile(bad)).reason()).as("server " + bad).isEqualTo(Reason.SERVER_INVALID);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1914")
    @Test
    @DisplayName("HK-044 a file of the wrong shape is CORRUPT: another number of lines, a wrong prefix, text that is not UTF-8, an empty file")
    void corruptShapes() {
        String good = text(FILE.encode(FILE.newKeyPair()));
        assertThat(parseReason(bytes(good + "extra=1\n"))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(bytes(good.substring(0, good.lastIndexOf("public-key="))))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(bytes(good.replace("server=", "srv=")))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(bytes(good.replace("private-key=", "secret=")))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(bytes(good.replace("public-key=", "key=")))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(new byte[0])).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(new byte[] {(byte) 0xC3, (byte) 0x28, '\n', '\n', '\n'})).isEqualTo(Reason.CORRUPT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6967")
    @Test
    @DisplayName("HK-045 a private key in another encoding than the one this file writes is CORRUPT, though the JDK would read it: "
            + "the length of its sequence in the long form, or text around it")
    void nonCanonicalPrivateKeys() {
        KeyPair pair = FILE.newKeyPair();
        byte[] der = pair.getPrivate().getEncoded();
        // 30 2e ... becomes 30 81 2e ...: the same key, its outer length written in the long form
        byte[] longForm = new byte[der.length + 1];
        longForm[0] = 0x30;
        longForm[1] = (byte) 0x81;
        System.arraycopy(der, 1, longForm, 2, der.length - 1);
        String publicKey = PublicKeys.encode(pair.getPublic());
        assertThat(parseReason(bytes(content(base64(longForm), publicKey)))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(bytes(content(base64(der) + " ", publicKey)))).isEqualTo(Reason.CORRUPT);
        assertThat(FILE.parse(bytes(content(base64(der), publicKey))).publicKey()).isEqualTo(pair.getPublic());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1905")
    @Test
    @DisplayName("HK-044 a file of another server (a copied key file) is SERVER_MISMATCH")
    void mismatch() {
        byte[] content = FILE.encode(FILE.newKeyPair());
        assertThat(refusal(() -> new HostKeyFile("other").parse(content)).reason()).isEqualTo(Reason.SERVER_MISMATCH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1913")
    @ParameterizedTest
    @ValueSource(strings = {"not base64 !!", "AAAA"})
    @DisplayName("HK-044 a private key text that is not base64 or not a key is CORRUPT; for the bad base64 the cause is dropped (its message names a character of the key text)")
    void badPrivateKey(String privateText) {
        String file = content(privateText, base64(FILE.newKeyPair().getPublic().getEncoded()));
        HostKeyException refused = refusal(() -> FILE.parse(bytes(file)));
        assertThat(refused.reason()).isEqualTo(Reason.CORRUPT);
        if (privateText.contains("!")) {
            assertThat(refused.getCause()).isNull();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1910")
    @Test
    @DisplayName("HK-044 a public key that is not a key is CORRUPT; a private and a public key of two pairs are KEY_MISMATCH")
    void badPublicKeyAndPairs() {
        KeyPair pair = FILE.newKeyPair();
        KeyPair another = FILE.newKeyPair();
        String privateText = base64(pair.getPrivate().getEncoded());
        assertThat(parseReason(bytes(content(privateText, "AAAA")))).isEqualTo(Reason.CORRUPT);
        assertThat(parseReason(bytes(content(privateText, base64(another.getPublic().getEncoded())))))
                .isEqualTo(Reason.KEY_MISMATCH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1912")
    @Test
    @DisplayName("HK-044 the private key never appears in the text of the key, nor in the exception of a refused file")
    void privateKeyStaysInside() {
        KeyPair pair = FILE.newKeyPair();
        String privateText = base64(pair.getPrivate().getEncoded());
        assertThat(FILE.key(pair).toString()).doesNotContain(privateText).isEqualTo("HostKey[server=ledger]");
        HostKeyException refused = refusal(() -> FILE.parse(bytes(content(privateText, "AAAA"))));
        assertThat(refused.getMessage()).doesNotContain(privateText);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1908")
    @Test
    @DisplayName("HK-044 the exception names the reason and nothing else: no key material, no file name")
    void exceptionIsTheReason() {
        HostKeyException withCause = new HostKeyException(Reason.IO_FAILED, new java.io.IOException("disk"));
        assertThat(withCause.getMessage()).isEqualTo("IO_FAILED");
        assertThat(withCause.reason()).isEqualTo(Reason.IO_FAILED);
        assertThat(new HostKeyException(Reason.CORRUPT, null).getCause()).isNull();
    }
}
