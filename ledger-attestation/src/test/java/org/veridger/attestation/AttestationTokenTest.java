// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.attestation.AttestationFixtures.EMPTY_ARGUMENTS;
import static org.veridger.attestation.AttestationFixtures.KEY_ID;
import static org.veridger.attestation.AttestationFixtures.OTHER_KEY_ID;
import static org.veridger.attestation.AttestationFixtures.OTHER_SIGNER;
import static org.veridger.attestation.AttestationFixtures.FOREIGN;
import static org.veridger.attestation.AttestationFixtures.SIGNER;
import static org.veridger.attestation.AttestationFixtures.assertRefused;
import static org.veridger.attestation.AttestationFixtures.part;
import static org.veridger.attestation.AttestationFixtures.text;
import static org.veridger.attestation.AttestationFixtures.utf8;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationException.Reason;

/** The text form of a host attestation token: ATT-001 to ATT-008, ATT-035, OPK-015, PCS-040, CMP-01, CMP-02. */
@VeridgerKind("UNIT")
class AttestationTokenTest {

    private static final String OTHER_ARGUMENTS = ArgumentsDigest.of(Map.of("a", 1));
    private static final AttestationClaims CLAIMS = new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS,
            1_700_000_000L, KEY_ID);
    private static final String SIGNED = AttestationToken.sign(CLAIMS, SIGNER.getPrivate()).text();
    private static final String[] PARTS = SIGNED.split("\\.", -1);
    private static final String SIGNATURE = PARTS[8];

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1758")
    @Test
    @DisplayName("ATT-001 a signed token has the text ala5.<client version>.<author>.<tool>.<operation key>.<arguments digest>.<issued "
            + "at>.<key id>.<signature> and parses back to the same claims (OPK-015: the fifth part is the operation key; CMP-01: the "
            + "second part is the version of the build)")
    void roundTrip() {
        AttestationToken parsed = AttestationToken.parse(SIGNED);

        assertThat(PARTS).hasSize(9);
        assertThat(PARTS[0]).isEqualTo("ala5");
        assertThat(text(PARTS[1])).isEqualTo(ProductVersion.current().text());
        assertThat(text(PARTS[2])).isEqualTo("claude:s1");
        assertThat(text(PARTS[3])).isEqualTo("ledger_save");
        assertThat(text(PARTS[4])).isEqualTo("r1");
        assertThat(PARTS[5]).isEqualTo(EMPTY_ARGUMENTS);
        assertThat(PARTS[6]).isEqualTo("1700000000");
        assertThat(PARTS[7]).isEqualTo(KEY_ID);
        assertThat(Base64.getUrlDecoder().decode(SIGNATURE)).hasSize(64);
        assertThat(parsed.claims()).isEqualTo(CLAIMS);
        assertThat(parsed.text()).isEqualTo(SIGNED);
        parsed.verify(SIGNER.getPublic());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1763")
    @Test
    @DisplayName("OPK-015 an operation key of any content (dots, spaces, line feeds, non-ASCII, 128 characters, empty) is the fifth part, "
            + "round trips and verifies")
    void operationKeyRoundTrip() {
        for (String key : List.of("a.b.c", "with space", "line\nfeed", "작업-키/1", "k".repeat(128), "")) {
            AttestationClaims claims = new AttestationClaims("claude:s1", "ledger_save", key, EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID);
            String signed = AttestationToken.sign(claims, SIGNER.getPrivate()).text();

            AttestationToken parsed = AttestationToken.parse(signed);

            assertThat(signed.split("\\.", -1)).as(key).hasSize(9);
            assertThat(parsed.claims()).isEqualTo(claims);
            parsed.verify(SIGNER.getPublic());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1752")
    @Test
    @DisplayName("ATT-006 an empty operation key and an empty author are empty parts and round trip; non-ASCII values round trip")
    void emptyAndNonAsciiValues() {
        for (AttestationClaims claims : List.of(
                new AttestationClaims("claude:s1", "ledger_whoami", "", EMPTY_ARGUMENTS, 0, KEY_ID),
                new AttestationClaims("", "", "", OTHER_ARGUMENTS, 5, KEY_ID),
                new AttestationClaims("claude:세션-1", "ledger_저장", "요청", EMPTY_ARGUMENTS, 1_900_000_000L, KEY_ID))) {
            AttestationToken parsed = AttestationToken.parse(AttestationToken.sign(claims, SIGNER.getPrivate()).text());

            assertThat(parsed.claims()).isEqualTo(claims);
            parsed.verify(SIGNER.getPublic());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1756")
    @Test
    @DisplayName("ATT-002 the signature verifies with the key of the signer and with no other key")
    void verifiesOnlyWithTheSignersKey() {
        AttestationToken token = AttestationToken.parse(SIGNED);

        token.verify(SIGNER.getPublic());
        assertRefused(() -> token.verify(OTHER_SIGNER.getPublic()), Reason.SIGNATURE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1762")
    @Test
    @DisplayName("ATT-002 a key that is no Ed25519 key cannot sign a token, and a token checked with such a key is KEY_INVALID")
    void aKeyOfAnotherAlgorithmIsRefused() {
        AttestationToken token = AttestationToken.parse(SIGNED);

        assertThatThrownBy(() -> AttestationToken.sign(CLAIMS, FOREIGN.getPrivate())).isInstanceOf(IllegalArgumentException.class);
        assertRefused(() -> token.verify(FOREIGN.getPublic()), Reason.KEY_INVALID);
    }

    static Stream<AttestationClaims> tampered() {
        String nextMinor = new ProductVersion(ProductVersion.current().major(), ProductVersion.current().minor() + 1,
                ProductVersion.current().patch()).text();
        return Stream.of(
                new AttestationClaims("claude:s2", "ledger_save", "r1", EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID),
                new AttestationClaims("claude:s1", "ledger_link", "r1", EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID),
                new AttestationClaims("claude:s1", "ledger_save", "r2", EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID),
                new AttestationClaims("claude:s1", "ledger_save", "", EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID),
                new AttestationClaims("claude:s1", "ledger_save", "r1", OTHER_ARGUMENTS, 1_700_000_000L, KEY_ID),
                new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, 1_700_000_001L, KEY_ID),
                new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, 1_700_000_000L, OTHER_KEY_ID),
                new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID, nextMinor));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1749")
    @ParameterizedTest(name = "{0}")
    @MethodSource("tampered")
    @DisplayName("ATT-003 and ATT-035 a token whose author, tool, operation key, arguments digest, time, key id or client version "
            + "(CMP-01) was changed after signing is SIGNATURE_INVALID")
    void changedClaimsInvalidateTheSignature(AttestationClaims changed) {
        String forged = String.join(".", "ala5", part(changed.clientVersion()), part(changed.author()), part(changed.tool()),
                part(changed.operationKey()), changed.argumentsDigest(), Long.toString(changed.issuedAt()), changed.keyId(), SIGNATURE);

        AttestationToken token = AttestationToken.parse(forged);

        assertThat(token.claims()).isEqualTo(changed);
        assertRefused(() -> token.verify(SIGNER.getPublic()), Reason.SIGNATURE_INVALID);
    }

    /** The parts of the valid token with one part replaced. */
    private static String replaced(int index, String replacement) {
        String[] changed = PARTS.clone();
        changed[index] = replacement;
        return String.join(".", changed);
    }

    static Stream<String> malformed() {
        String rest = SIGNED.substring("ala5.".length());
        return Stream.of(
                "", "claude:abc", "ala5", "ala5.a.b.c.d.e.f.g", SIGNED + ".extra",
                "ala4." + rest, "ala6." + rest, "ALA5." + rest, "pgla2." + rest,
                // the version 4 text (no client version): eight parts
                String.join(".", "ala4", PARTS[2], PARTS[3], PARTS[4], PARTS[5], PARTS[6], PARTS[7], SIGNATURE),
                replaced(1, part("15.0")), replaced(1, part("v15.0.0")), replaced(1, part("15.0.0-rc.1")), replaced(1, part("015.0.0")),
                replaced(1, ""),
                replaced(2, "a*"), replaced(2, PARTS[2] + "="), replaced(2, "/w"), replaced(2, "gA"),
                // base64url that decodes, but is not the canonical text of its bytes (padding, stray trailing bits)
                replaced(2, "QQ=="), replaced(2, "QR"),
                replaced(5, PARTS[5].toUpperCase(java.util.Locale.ROOT)), replaced(5, PARTS[5].substring(1)), replaced(5, PARTS[5] + "0"),
                replaced(5, ""),
                replaced(6, "-1"), replaced(6, "01"), replaced(6, "1e3"), replaced(6, ""), replaced(6, "1234567890123456"),
                replaced(7, ""), replaced(7, PARTS[7].toUpperCase(java.util.Locale.ROOT)), replaced(7, PARTS[7].substring(1)),
                replaced(7, PARTS[7] + "0"),
                replaced(8, SIGNATURE.substring(0, SIGNATURE.length() - 2)), replaced(8, SIGNATURE + "AA"), replaced(8, ""),
                SIGNED + "x".repeat(2100));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1757")
    @ParameterizedTest
    @MethodSource("malformed")
    @DisplayName("ATT-007 text that is not a canonical token (wrong shape, older or later format, bad or non-canonical encoding, a "
            + "client version that is no MAJOR.MINOR.PATCH, bad digest, time, key id or sizes) is MALFORMED")
    void malformedTextIsRefused(String text) {
        assertRefused(() -> AttestationToken.parse(text), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6787")
    @ParameterizedTest
    @NullSource
    @DisplayName("ATT-007 no text at all (null) is MALFORMED")
    void nullIsRefused(String none) {
        assertRefused(() -> AttestationToken.parse(none), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5860")
    @Test
    @DisplayName("ATT-007 a token of exactly the longest length is read; one character more is MALFORMED before anything else is read")
    void theLongestTokenIsRead() {
        int unfilled = AttestationToken.sign(claimsWith("", ""), SIGNER.getPrivate()).text().length();
        AttestationClaims exact = null;
        // the author and the operation key are base64url without padding: n bytes take (4n + 2) / 3 characters
        for (int author = (AttestationToken.MAX_LENGTH - unfilled) * 3 / 4; exact == null; author--) {
            for (int key = 0; key < 4 && exact == null; key++) {
                if (unfilled + (4 * author + 2) / 3 + (4 * key + 2) / 3 == AttestationToken.MAX_LENGTH) {
                    exact = claimsWith("a".repeat(author), "r".repeat(key));
                }
            }
        }
        String atTheLimit = AttestationToken.sign(exact, SIGNER.getPrivate()).text();

        assertThat(atTheLimit).hasSize(AttestationToken.MAX_LENGTH);
        assertThat(AttestationToken.parse(atTheLimit).claims()).isEqualTo(exact);
        assertRefused(() -> AttestationToken.parse(atTheLimit + "A"), Reason.MALFORMED);
    }

    private static AttestationClaims claimsWith(String author, String operationKey) {
        return new AttestationClaims(author, "ledger_save", operationKey, EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1753")
    @Test
    @DisplayName("ATT-007 bytes that are not UTF-8 in the author part are MALFORMED")
    void authorMustBeUtf8() {
        String notUtf8 = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {(byte) 0xC3, (byte) 0x28});

        assertRefused(() -> AttestationToken.parse(replaced(2, notUtf8)), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1751")
    @Test
    @DisplayName("PCS-040 a text of an earlier version (pgla1 without an arguments digest, ala3 without a key id) is MALFORMED like any "
            + "other text, and never accepted")
    void earlierVersionsAreMalformed() {
        String versionOne = String.join(".", "pgla1", part("claude:s1"), part("ledger_save"), part("r1"), "1700000000", SIGNATURE);
        String versionThree = String.join(".", "ala3", part("claude:s1"), part("ledger_save"), part("r1"), EMPTY_ARGUMENTS,
                "1700000000", SIGNATURE);

        assertRefused(() -> AttestationToken.parse(versionOne), Reason.MALFORMED);
        assertRefused(() -> AttestationToken.parse(versionThree), Reason.MALFORMED);
        assertRefused(() -> AttestationToken.parse("pgla1."), Reason.MALFORMED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1755")
    @Test
    @DisplayName("ATT-008 toString shows the claims and neither the signature nor the text of the token; a refused text is not repeated "
            + "in the message")
    void toStringHidesTheSignature() {
        AttestationToken token = AttestationToken.parse(SIGNED);

        assertThat(token.toString()).contains("claude:s1").doesNotContain(SIGNATURE).doesNotContain(SIGNED);
        assertThatThrownBy(() -> AttestationToken.parse("ala5.x")).hasMessageNotContaining("ala5.x");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1733")
    @DisplayName("CMP-02 a token of a format before this one names a client older than 15.0.0, a later format the version in its second "
            + "part; this format, other texts and a later format without a version name none")
    void otherGenerationClient() {
        String rest = SIGNED.substring(SIGNED.indexOf('.', "ala5.".length()) + 1);

        assertThat(AttestationToken.BEFORE_VERSIONED).isEqualTo("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala4." + rest)).contains("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala3.a.b.c")).contains("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala0")).contains("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient(SIGNED)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6." + part("16.0.0") + "." + rest)).contains("16.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala17." + part("19.4.1"))).contains("19.4.1");
        assertThat(AttestationToken.otherGenerationClient("ala6." + part("sixteen") + "." + rest)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6.%%." + rest)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6.wyg." + rest)).as("not UTF-8").isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6")).isEmpty();
        for (String other : List.of("pgla1.x.y", "ALA4.x", "ala04.x", "ala-1.x", "alax.y", "claude:s.1", "", "ala" + "9".repeat(10))) {
            assertThat(AttestationToken.otherGenerationClient(other)).as(other).isEmpty();
        }
        assertThat(AttestationToken.otherGenerationClient(null)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5861")
    @Test
    @DisplayName("CMP-02 the version of a later format is read from a text of exactly the longest length, and not from a longer one")
    void otherGenerationClientStopsAtTheLongestLength() {
        String head = "ala6." + part("16.0.0") + ".";
        String atTheLimit = head + "x".repeat(AttestationToken.MAX_LENGTH - head.length());

        assertThat(atTheLimit).hasSize(AttestationToken.MAX_LENGTH);
        assertThat(AttestationToken.otherGenerationClient(atTheLimit)).contains("16.0.0");
        assertThat(AttestationToken.otherGenerationClient(atTheLimit + "x")).isEmpty();
        assertThat(utf8(Base64.getUrlDecoder().decode(part("16.0.0")))).isEqualTo("16.0.0");
    }
}
