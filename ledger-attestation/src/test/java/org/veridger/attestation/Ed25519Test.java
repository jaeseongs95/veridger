// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.attestation.AttestationFixtures.FOREIGN;
import static org.veridger.attestation.AttestationFixtures.OTHER_SIGNER;
import static org.veridger.attestation.AttestationFixtures.SIGNER;
import static org.veridger.attestation.AttestationFixtures.assertRefused;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationException.Reason;

/** The one Ed25519 signature and base64url text of the module, and that the token and the JWS take both from it. */
@VeridgerKind("UNIT")
class Ed25519Test {

    private static final byte[] DATA = "signed bytes".getBytes(StandardCharsets.UTF_8);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6790")
    @Test
    @DisplayName("a canonical base64url text is read back to its bytes, the empty text to no bytes")
    void canonicalTextIsRead() {
        assertThat(Ed25519.decodeCanonical("YQ")).containsExactly('a');
        assertThat(Ed25519.decodeCanonical("")).isEmpty();
        assertThat(Ed25519.encode(new byte[] {(byte) 0xfb, (byte) 0xff})).isEqualTo("-_8");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6791")
    @ParameterizedTest
    @ValueSource(strings = {"YQ==", "YR", "Y+8", "Y/8", "Y Q", "Y"})
    @DisplayName("padding, stray bits in the last character, the other alphabet, a space and a lone character are MALFORMED")
    void otherTextsAreMalformed(String text) {
        assertRefused(() -> Ed25519.decodeCanonical(text), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6792")
    @Test
    @DisplayName("a signature verifies under its key; another key, other bytes and a signature of the wrong length are SIGNATURE_INVALID; a key of another algorithm is KEY_INVALID")
    void signAndVerify() {
        byte[] signature = Ed25519.sign(DATA, SIGNER.getPrivate());
        Ed25519.verify(DATA, signature, SIGNER.getPublic());
        assertRefused(() -> Ed25519.verify(DATA, signature, OTHER_SIGNER.getPublic()), Reason.SIGNATURE_INVALID);
        assertRefused(() -> Ed25519.verify("other".getBytes(StandardCharsets.UTF_8), signature, SIGNER.getPublic()),
                Reason.SIGNATURE_INVALID);
        assertRefused(() -> Ed25519.verify(DATA, new byte[3], SIGNER.getPublic()), Reason.SIGNATURE_INVALID);
        assertRefused(() -> Ed25519.verify(DATA, signature, FOREIGN.getPublic()), Reason.KEY_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6793")
    @Test
    @DisplayName("the two keys of one pair are a pair; keys of two pairs, and a key of another algorithm on either side, are KEY_INVALID")
    void aPairIsCheckedBySigning() {
        Ed25519Jws.requirePair(SIGNER.getPrivate(), SIGNER.getPublic());
        assertRefused(() -> Ed25519Jws.requirePair(SIGNER.getPrivate(), OTHER_SIGNER.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.requirePair(OTHER_SIGNER.getPrivate(), SIGNER.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.requirePair(FOREIGN.getPrivate(), SIGNER.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.requirePair(SIGNER.getPrivate(), FOREIGN.getPublic()), Reason.KEY_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6794")
    @Test
    @DisplayName("the token and the JWS refuse the same non-canonical signature text, and the same key of another algorithm, for the same reason")
    void tokenAndJwsAgree() {
        AttestationToken token = AttestationToken.sign(new AttestationClaims("claude:s1", "ledger_save", "r1",
                AttestationFixtures.EMPTY_ARGUMENTS, 1_700_000_000L, AttestationFixtures.KEY_ID), SIGNER.getPrivate());
        String tokenText = token.text();
        String jws = Ed25519Jws.sign("{}".getBytes(StandardCharsets.UTF_8), "{}".getBytes(StandardCharsets.UTF_8),
                SIGNER.getPrivate());
        // the last character of a 64-byte signature carries 4 bits of padding: flipping the lowest gives the same bytes in a
        // non-canonical text
        assertRefused(() -> AttestationToken.parse(strayBit(tokenText)), Reason.MALFORMED);
        assertRefused(() -> Ed25519Jws.verify(strayBit(jws), _ -> SIGNER.getPublic()), Reason.MALFORMED);

        assertRefused(() -> token.verify(FOREIGN.getPublic()), Reason.KEY_INVALID);
        assertRefused(() -> Ed25519Jws.verify(jws, _ -> FOREIGN.getPublic()), Reason.KEY_INVALID);
    }

    private static String strayBit(String text) {
        char last = text.charAt(text.length() - 1);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        char changed = alphabet.charAt(alphabet.indexOf(last) ^ 1);
        return text.substring(0, text.length() - 1) + changed;
    }
}
