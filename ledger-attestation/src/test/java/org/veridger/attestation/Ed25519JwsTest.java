// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Ed25519JwsTest {

    private static KeyPair generateKeyPair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    @Test
    @DisplayName("OAUTH-ATT-01: pure-JDK Ed25519 JWS signing, verification, tamper rejection, and raw coordinate extraction")
    void signAndVerifyRoundTripPreservesHeaderAndPayload() throws Exception {
        KeyPair pair = generateKeyPair();
        byte[] header = "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"k1\"}".getBytes(StandardCharsets.UTF_8);
        byte[] payload = "{\"sub\":\"oauth:s1\",\"exp\":1800000000}".getBytes(StandardCharsets.UTF_8);

        String compact = Ed25519Jws.sign(header, payload, pair.getPrivate());

        assertThat(Ed25519Jws.looksLikeCompactJws(compact)).isTrue();
        Ed25519Jws.Verified verified = Ed25519Jws.verify(compact, ignored -> pair.getPublic());
        assertThat(verified.headerBytes()).isEqualTo(header);
        assertThat(verified.payloadBytes()).isEqualTo(payload);
        assertThat(verified.toString()).doesNotContain("oauth:s1");
    }

    @Test
    void tamperedPayloadOrWrongKeyFailsVerification() throws Exception {
        KeyPair pair = generateKeyPair();
        KeyPair other = generateKeyPair();
        byte[] header = "{\"alg\":\"EdDSA\"}".getBytes(StandardCharsets.UTF_8);
        byte[] payload = "{\"sub\":\"oauth:s1\"}".getBytes(StandardCharsets.UTF_8);

        String compact = Ed25519Jws.sign(header, payload, pair.getPrivate());
        String[] parts = compact.split("\\.");
        String tamperedPayload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"sub\":\"oauth:s2\"}".getBytes(StandardCharsets.UTF_8));
        String tampered = parts[0] + "." + tamperedPayload + "." + parts[2];

        assertThatThrownBy(() -> Ed25519Jws.verify(tampered, ignored -> pair.getPublic()))
                .isInstanceOf(AttestationException.class)
                .extracting(ex -> ((AttestationException) ex).reason())
                .isEqualTo(AttestationException.Reason.SIGNATURE_INVALID);
        assertThatThrownBy(() -> Ed25519Jws.verify(compact, ignored -> other.getPublic()))
                .isInstanceOf(AttestationException.class)
                .extracting(ex -> ((AttestationException) ex).reason())
                .isEqualTo(AttestationException.Reason.SIGNATURE_INVALID);
        assertThatThrownBy(() -> Ed25519Jws.verify(compact, ignored -> null))
                .isInstanceOf(AttestationException.class)
                .extracting(ex -> ((AttestationException) ex).reason())
                .isEqualTo(AttestationException.Reason.SIGNATURE_INVALID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "opaque-token-value", "a.b", "a.b.c.d", ".b.c", "a..c", "a.b.", "a=.b.c", "a.b.c="})
    void malformedCompactStringsAreRejected(String bad) throws Exception {
        KeyPair pair = generateKeyPair();
        assertThatThrownBy(() -> Ed25519Jws.verify(bad, ignored -> pair.getPublic()))
                .isInstanceOf(AttestationException.class)
                .extracting(ex -> ((AttestationException) ex).reason())
                .isEqualTo(AttestationException.Reason.MALFORMED);
    }

    @Test
    void privateKeyRoundTripAndJwkCoordinateExtraction() throws Exception {
        KeyPair pair = generateKeyPair();
        String encoded = Ed25519Jws.encodePrivateKey(pair.getPrivate());
        PrivateKey decoded = Ed25519Jws.decodePrivateKey(encoded);

        String x = Ed25519Jws.jwkThumbprintX(pair.getPublic());
        String kid = Ed25519Jws.keyIdOf(pair.getPublic());

        assertThat(decoded.getEncoded()).isEqualTo(pair.getPrivate().getEncoded());
        assertThat(java.util.Base64.getUrlDecoder().decode(x)).hasSize(32);
        assertThat(kid).hasSize(32).matches("[0-9a-f]{32}");
        assertThatThrownBy(() -> Ed25519Jws.decodePrivateKey(null)).isInstanceOf(AttestationException.class);
        assertThatThrownBy(() -> Ed25519Jws.decodePrivateKey("not-base64!")).isInstanceOf(AttestationException.class);
    }
}
