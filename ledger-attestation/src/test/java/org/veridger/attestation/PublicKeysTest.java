// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.attestation.AttestationFixtures.OTHER_SIGNER;
import static org.veridger.attestation.AttestationFixtures.SIGNER;
import static org.veridger.attestation.AttestationFixtures.assertRefused;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationException.Reason;

/** ATT-010 to ATT-012: the text forms of an Ed25519 public key and its fingerprint. */
@VeridgerKind("UNIT")
class PublicKeysTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1783")
    @Test
    @DisplayName("ATT-010 a public key is its X.509 DER in standard base64 and reads back to the same key, white space around it ignored")
    void roundTrip() {
        PublicKey key = SIGNER.getPublic();
        String text = PublicKeys.encode(key);

        assertThat(Base64.getDecoder().decode(text)).isEqualTo(key.getEncoded()).hasSize(44);
        assertThat(PublicKeys.decode(text)).isEqualTo(key);
        assertThat(PublicKeys.decode("  " + text + "\n")).isEqualTo(key);
        assertThat(PublicKeys.canonical(" " + text + " ")).isEqualTo(text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1781")
    @Test
    @DisplayName("ATT-011 the fingerprint is the SHA-256 of the DER bytes in 64 lower-case hex characters, another for another key")
    void fingerprint() throws NoSuchAlgorithmException {
        PublicKey key = SIGNER.getPublic();
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));

        assertThat(PublicKeys.fingerprint(key)).isEqualTo(expected).matches("[0-9a-f]{64}");
        assertThat(PublicKeys.fingerprint(OTHER_SIGNER.getPublic())).isNotEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1784")
    @Test
    @DisplayName("ATT-011 a fingerprint text is exactly 64 lower-case hex characters (the key id of a token)")
    void fingerprintForm() {
        String fingerprint = PublicKeys.fingerprint(SIGNER.getPublic());

        assertThat(PublicKeys.isFingerprint(fingerprint)).isTrue();
        for (@Nullable String other : new @Nullable String[] {fingerprint.toUpperCase(Locale.ROOT), fingerprint.substring(1), fingerprint + "0", "g"
                + fingerprint.substring(1), "", null}) {
            assertThat(PublicKeys.isFingerprint(other)).as("%s", other).isFalse();
        }
    }

    /** The text of the key with another last character before the padding: the bits it changes are the ones a decoder leaves out. */
    private static String withUnusedBits(String canonical) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        int last = canonical.indexOf('=') - 1;
        return canonical.substring(0, last) + alphabet.charAt(alphabet.indexOf(canonical.charAt(last)) + 1) + "=";
    }

    static Stream<String> invalidKeys() {
        byte[] valid = SIGNER.getPublic().getEncoded();
        String canonical = PublicKeys.encode(SIGNER.getPublic());
        return Stream.of("", "not base64!", withUnusedBits(canonical), canonical.replace("=", ""),
                Base64.getEncoder().encodeToString(Arrays.copyOf(valid, valid.length + 1)),
                Base64.getEncoder().encodeToString(Arrays.copyOf(valid, valid.length - 1)),
                Base64.getEncoder().encodeToString(SIGNER.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(AttestationFixtures.X25519.getPublic().getEncoded()),
                Base64.getEncoder().encodeToString(AttestationFixtures.FOREIGN.getPublic().getEncoded()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1782")
    @ParameterizedTest
    @MethodSource("invalidKeys")
    @DisplayName("ATT-012 anything that is not a canonical Ed25519 X.509 public key (private key, other algorithm, damaged or padded "
            + "DER, bad base64, base64 with unused bits set or without its padding) is KEY_INVALID")
    void invalidKeys(String text) {
        assertRefused(() -> PublicKeys.decode(text), Reason.KEY_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6796")
    @ParameterizedTest
    @NullSource
    @DisplayName("ATT-012 no key text (null) is KEY_INVALID")
    void nullKey(String none) {
        assertRefused(() -> PublicKeys.decode(none), Reason.KEY_INVALID);
    }
}
