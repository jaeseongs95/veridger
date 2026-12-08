// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.EdECPoint;
import java.security.spec.NamedParameterSpec;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * OAP-19 (JWS): a compact JWS is refused when a segment is not canonical base64url or its signature is not 64 bytes,
 * a key of another algorithm neither signs nor verifies one and has no Ed25519 JWK, and two verified tokens are equal
 * exactly when their header and payload bytes are.
 */
class Ed25519JwsEdgeTest {

    private static final byte[] HEADER = "{\"alg\":\"EdDSA\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PAYLOAD = "{\"n\":1}".getBytes(StandardCharsets.UTF_8);

    private static KeyPair rsa() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Test
    @DisplayName("OAP-19: a short signature and a non-canonical segment are malformed")
    void malformedSegments() {
        KeyPair pair = Ed25519Jws.generateKeyPair();
        String token = Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate());
        int last = token.lastIndexOf('.');
        String shortSignature = token.substring(0, last + 1)
                + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        // "QQ" decodes to one byte; "QR" decodes to the same byte but is not its canonical encoding
        String nonCanonical = "QR" + token.substring(token.indexOf('.'));

        for (String refused : new String[] {shortSignature, nonCanonical}) {
            assertThatThrownBy(() -> Ed25519Jws.verify(refused, header -> pair.getPublic()))
                    .isInstanceOfSatisfying(AttestationException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.MALFORMED));
        }
    }

    @Test
    @DisplayName("OAP-19: a key of another algorithm cannot sign or verify a JWS and has no Ed25519 JWK")
    void foreignKeys() throws Exception {
        KeyPair rsa = rsa();
        String token = Ed25519Jws.sign(HEADER, PAYLOAD, Ed25519Jws.generateKeyPair().getPrivate());

        assertThatThrownBy(() -> Ed25519Jws.sign(HEADER, PAYLOAD, rsa.getPrivate()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Ed25519Jws.verify(token, header -> rsa.getPublic()))
                .isInstanceOfSatisfying(AttestationException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.KEY_INVALID));
        assertThatThrownBy(() -> Ed25519Jws.jwkThumbprintX(rsa.getPublic()))
                .isInstanceOfSatisfying(AttestationException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.KEY_INVALID));

        KeyPair x25519 = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        assertThat(x25519.getPublic().getEncoded()).hasSize(44);
        assertThatThrownBy(() -> Ed25519Jws.jwkThumbprintX(x25519.getPublic()))
                .isInstanceOfSatisfying(AttestationException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.KEY_INVALID));

        KeyPair ed448 = KeyPairGenerator.getInstance("Ed448").generateKeyPair();
        assertThatThrownBy(() -> Ed25519Jws.jwkThumbprintX(ed448.getPublic()))
                .isInstanceOfSatisfying(AttestationException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.KEY_INVALID));

        byte[] x25519Spki = x25519.getPublic().getEncoded();
        EdECPublicKey realEd25519 = (EdECPublicKey) Ed25519Jws.generateKeyPair().getPublic();
        for (EdECPublicKey bogus : new EdECPublicKey[] {
            fakeEdKey(null, realEd25519.getEncoded(), realEd25519.getPoint()),
            fakeEdKey(NamedParameterSpec.ED25519, null, realEd25519.getPoint()),
            fakeEdKey(NamedParameterSpec.ED25519, new byte[43], realEd25519.getPoint()),
            fakeEdKey(NamedParameterSpec.ED25519, x25519Spki, realEd25519.getPoint())
        }) {
            assertThatThrownBy(() -> Ed25519Jws.jwkThumbprintX(bogus))
                    .isInstanceOfSatisfying(AttestationException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.KEY_INVALID));
        }

        for (PrivateKey unexportable : new PrivateKey[] {fakePrivateKey(null), fakePrivateKey(new byte[0])}) {
            assertThatThrownBy(() -> Ed25519Jws.encodePrivateKey(unexportable))
                    .isInstanceOfSatisfying(AttestationException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(AttestationException.Reason.KEY_INVALID));
        }
    }

    private static EdECPublicKey fakeEdKey(NamedParameterSpec params, byte[] encoded, EdECPoint point) {
        return new EdECPublicKey() {
            @Override
            public NamedParameterSpec getParams() {
                return params;
            }

            @Override
            public EdECPoint getPoint() {
                return point;
            }

            @Override
            public String getAlgorithm() {
                return "EdDSA";
            }

            @Override
            public String getFormat() {
                return "X.509";
            }

            @Override
            public byte[] getEncoded() {
                return encoded == null ? null : encoded.clone();
            }
        };
    }

    private static PrivateKey fakePrivateKey(byte[] encoded) {
        return new PrivateKey() {
            @Override
            public String getAlgorithm() {
                return "EdDSA";
            }

            @Override
            public String getFormat() {
                return "PKCS#8";
            }

            @Override
            public byte[] getEncoded() {
                return encoded == null ? null : encoded.clone();
            }
        };
    }

    @Test
    @DisplayName("OAP-19: verified tokens are equal, with equal hash codes, exactly when their header and payload bytes are")
    void verifiedEquality() {
        KeyPair pair = Ed25519Jws.generateKeyPair();
        Ed25519Jws.Verified first = Ed25519Jws.verify(Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate()),
                header -> pair.getPublic());
        Ed25519Jws.Verified again = Ed25519Jws.verify(Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate()),
                header -> pair.getPublic());
        Ed25519Jws.Verified otherPayload = Ed25519Jws.verify(Ed25519Jws.sign(HEADER,
                "{\"n\":2}".getBytes(StandardCharsets.UTF_8), pair.getPrivate()), header -> pair.getPublic());
        Ed25519Jws.Verified otherHeader = Ed25519Jws.verify(Ed25519Jws.sign(
                "{\"alg\":\"EdDSA\",\"k\":1}".getBytes(StandardCharsets.UTF_8), PAYLOAD, pair.getPrivate()),
                header -> pair.getPublic());

        assertThat(first).isEqualTo(again).hasSameHashCodeAs(again);
        assertThat(first).isNotEqualTo(otherPayload).isNotEqualTo(otherHeader).isNotEqualTo("Verified");
        assertThat(first.headerBytes()).isEqualTo(HEADER);
        assertThat(first.payloadBytes()).isEqualTo(PAYLOAD);
        assertThat(first.toString()).contains(HEADER.length + "B");
    }
}
