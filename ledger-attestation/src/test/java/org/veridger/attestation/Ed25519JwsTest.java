// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.attestation.AttestationFixtures.OTHER_SIGNER;
import static org.veridger.attestation.AttestationFixtures.FOREIGN;
import static org.veridger.attestation.AttestationFixtures.SIGNER;
import static org.veridger.attestation.AttestationFixtures.assertRefused;

import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.EdECPoint;
import java.security.spec.NamedParameterSpec;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationException.Reason;

/** OAUTH-ATT-01, OAP-19: the compact Ed25519 JWS of the OAuth access tokens, in plain JDK code. */
@VeridgerKind("UNIT")
class Ed25519JwsTest {

    private static final byte[] HEADER = "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"k1\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PAYLOAD = "{\"sub\":\"oauth:s1\",\"exp\":1800000000}".getBytes(StandardCharsets.UTF_8);
    private static final String SIGNED = Ed25519Jws.sign(HEADER, PAYLOAD, SIGNER.getPrivate());

    private static String segment(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1787")
    @Test
    @DisplayName("OAUTH-ATT-01 a signed JWS is three canonical segments, verifies with the key of the signer and gives back the header "
            + "and the payload; its text form shows neither")
    void signAndVerifyRoundTripPreservesHeaderAndPayload() {
        Ed25519Jws.Verified verified = Ed25519Jws.verify(SIGNED, _ -> SIGNER.getPublic());

        assertThat(SIGNED.split("\\.", -1)).hasSize(3).startsWith(segment(HEADER), segment(PAYLOAD));
        assertThat(Ed25519Jws.looksLikeCompactJws(SIGNED)).isTrue();
        assertThat(verified.headerBytes()).isEqualTo(HEADER);
        assertThat(verified.payloadBytes()).isEqualTo(PAYLOAD);
        assertThat(verified.toString()).doesNotContain("oauth:s1").contains(HEADER.length + "B");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1786")
    @Test
    @DisplayName("OAUTH-ATT-01 a changed payload, another key and no key are SIGNATURE_INVALID")
    void tamperedPayloadOrWrongKeyFailsVerification() {
        String[] parts = SIGNED.split("\\.");
        String tampered = parts[0] + "." + segment("{\"sub\":\"oauth:s2\"}".getBytes(StandardCharsets.UTF_8)) + "." + parts[2];

        assertRefused(() -> Ed25519Jws.verify(tampered, _ -> SIGNER.getPublic()), Reason.SIGNATURE_INVALID);
        assertRefused(() -> Ed25519Jws.verify(SIGNED, _ -> OTHER_SIGNER.getPublic()), Reason.SIGNATURE_INVALID);
        assertRefused(() -> Ed25519Jws.verify(SIGNED, _ -> null), Reason.SIGNATURE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1785")
    @ParameterizedTest
    @ValueSource(strings = {"", "opaque-token-value", "a.b", "a.b.c.d", ".b.c", "a..c", "a.b.", "a=.b.c", "a.b.c=", "=QQ.QQ.QQ"})
    @DisplayName("OAP-19 a text that is not three non-empty unpadded segments is MALFORMED")
    void malformedCompactStringsAreRejected(String bad) {
        assertRefused(() -> Ed25519Jws.verify(bad, _ -> SIGNER.getPublic()), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5862")
    @Test
    @DisplayName("OAP-19 the quick shape check takes exactly three non-empty segments of at most 4096 characters")
    void theShapeCheckAtItsBoundaries() {
        String longest = "a".repeat(Ed25519Jws.MAX_COMPACT_LENGTH - 4) + ".b.c";

        assertThat(Ed25519Jws.looksLikeCompactJws("a.b.c")).isTrue();
        assertThat(Ed25519Jws.looksLikeCompactJws(longest)).isTrue();
        assertThat(Ed25519Jws.looksLikeCompactJws("a" + longest)).isFalse();
        for (@Nullable String other : new @Nullable String[] {null, "", ".b.c", "a..c", "a.b.", "a.b.c.d", "a.b", "abc"}) {
            assertThat(Ed25519Jws.looksLikeCompactJws(other)).as("%s", other).isFalse();
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1769")
    @DisplayName("OAP-19 a signature that is not 64 bytes and a segment that is not the canonical base64url of its bytes are MALFORMED")
    void aShortSignatureOrANonCanonicalSegmentIsMalformed() {
        String shortSignature = SIGNED.substring(0, SIGNED.lastIndexOf('.') + 1) + segment(new byte[32]);
        // "QQ" is one byte; "QR" decodes to the same byte but is not its canonical text
        String nonCanonical = "QR" + SIGNED.substring(SIGNED.indexOf('.'));

        assertRefused(() -> Ed25519Jws.verify(shortSignature, _ -> SIGNER.getPublic()), Reason.MALFORMED);
        assertRefused(() -> Ed25519Jws.verify(nonCanonical, _ -> SIGNER.getPublic()), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1788")
    @Test
    @DisplayName("OAUTH-ATT-01 a private key round trips through its PKCS#8 text; the JWK x is the raw 32-byte key and the key id 32 hex "
            + "characters of the fingerprint; no text, bad base64 and a key that is not canonical are KEY_INVALID")
    void privateKeyRoundTripAndJwkCoordinateExtraction() {
        String encoded = Ed25519Jws.encodePrivateKey(SIGNER.getPrivate());
        byte[] padded = java.util.Arrays.copyOf(SIGNER.getPrivate().getEncoded(), SIGNER.getPrivate().getEncoded().length + 1);

        assertThat(Ed25519Jws.decodePrivateKey(encoded).getEncoded()).isEqualTo(SIGNER.getPrivate().getEncoded());
        assertThat(Base64.getUrlDecoder().decode(Ed25519Jws.jwkThumbprintX(SIGNER.getPublic()))).hasSize(32)
                .isEqualTo(java.util.Arrays.copyOfRange(SIGNER.getPublic().getEncoded(), 12, 44));
        assertThat(Ed25519Jws.keyIdOf(SIGNER.getPublic())).isEqualTo(PublicKeys.fingerprint(SIGNER.getPublic()).substring(0, 32));
        assertRefused(() -> Ed25519Jws.decodePrivateKey("not-base64!"), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.decodePrivateKey(Base64.getEncoder().encodeToString(padded)), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.decodePrivateKey(Base64.getEncoder().encodeToString(FOREIGN.getPrivate().getEncoded())),
                Reason.KEY_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6788")
    @Test
    @DisplayName("OAUTH-ATT-01 a private key has one text: white space around or inside it and padding after it are KEY_INVALID")
    void aPrivateKeyHasOneText() {
        String encoded = Ed25519Jws.encodePrivateKey(SIGNER.getPrivate());
        for (String other : new String[] {" " + encoded, encoded + "\n", encoded + " ", "\t" + encoded, encoded + "=",
                encoded.substring(0, 8) + "\n" + encoded.substring(8)}) {
            assertRefused(() -> Ed25519Jws.decodePrivateKey(other), Reason.KEY_INVALID);
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1770")
    @DisplayName("OAP-19 a key of another algorithm cannot sign or verify a JWS and has no Ed25519 JWK, nor has a key that only claims to "
            + "be Ed25519; a private key that cannot be exported has no text")
    void aKeyOfAnotherAlgorithmIsRefused() {
        EdECPublicKey real = (EdECPublicKey) SIGNER.getPublic();
        byte[] x25519 = AttestationFixtures.X25519.getPublic().getEncoded();

        assertThatThrownBy(() -> Ed25519Jws.sign(HEADER, PAYLOAD, FOREIGN.getPrivate())).isInstanceOf(IllegalArgumentException.class);
        assertRefused(() -> Ed25519Jws.verify(SIGNED, _ -> FOREIGN.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.jwkThumbprintX(FOREIGN.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.jwkThumbprintX(AttestationFixtures.X25519.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.jwkThumbprintX(AttestationFixtures.ED448.getPublic()), Reason.KEY_INVALID);
        for (EdECPublicKey pretender : new EdECPublicKey[] {publicKey(null, real.getEncoded(), real.getPoint()),
                publicKey(NamedParameterSpec.ED25519, null, real.getPoint()),
                publicKey(NamedParameterSpec.ED25519, new byte[43], real.getPoint()),
                publicKey(NamedParameterSpec.ED25519, x25519, real.getPoint())}) {
            assertRefused(() -> Ed25519Jws.jwkThumbprintX(pretender), Reason.KEY_INVALID);
        }
        assertRefused(() -> Ed25519Jws.encodePrivateKey(privateKey(null)), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.encodePrivateKey(privateKey(new byte[0])), Reason.KEY_INVALID);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1771")
    @DisplayName("OAP-19 verified tokens are equal, with equal hash codes, exactly when their header and payload bytes are")
    void verifiedTokensAreEqualByTheirBytes() {
        byte[] otherPayload = "{\"n\":2}".getBytes(StandardCharsets.UTF_8);
        byte[] otherHeader = "{\"alg\":\"EdDSA\",\"k\":1}".getBytes(StandardCharsets.UTF_8);
        Ed25519Jws.Verified first = verified(HEADER, PAYLOAD);
        Ed25519Jws.Verified again = verified(HEADER, PAYLOAD);
        Ed25519Jws.Verified swapped = verified(PAYLOAD, HEADER);

        assertThat(first).isEqualTo(again).hasSameHashCodeAs(again);
        assertThat(first).isNotEqualTo(verified(HEADER, otherPayload)).isNotEqualTo(verified(otherHeader, PAYLOAD))
                .isNotEqualTo(swapped);
        assertThat(first.equals(new Object())).as("a value of another type is not equal").isFalse();
        assertThat(first.hashCode()).isNotEqualTo(swapped.hashCode()).isNotEqualTo(verified(HEADER, otherPayload).hashCode());
    }

    private static Ed25519Jws.Verified verified(byte[] header, byte[] payload) {
        return Ed25519Jws.verify(Ed25519Jws.sign(header, payload, SIGNER.getPrivate()), ignored -> SIGNER.getPublic());
    }

    private static EdECPublicKey publicKey(@Nullable NamedParameterSpec params, byte @Nullable [] encoded, EdECPoint point) {
        return new EdECPublicKey() {
            @Override
            public @Nullable NamedParameterSpec getParams() {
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
            public byte @Nullable [] getEncoded() {
                return encoded == null ? null : encoded.clone();
            }
        };
    }

    private static PrivateKey privateKey(byte @Nullable [] encoded) {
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
            public byte @Nullable [] getEncoded() {
                return encoded == null ? null : encoded.clone();
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6789")
    @ParameterizedTest
    @NullSource
    @DisplayName("OAUTH-ATT-01 no private key text (null) is KEY_INVALID")
    void noPrivateKeyText(String none) {
        assertRefused(() -> Ed25519Jws.decodePrivateKey(none), Reason.KEY_INVALID);
    }
}
