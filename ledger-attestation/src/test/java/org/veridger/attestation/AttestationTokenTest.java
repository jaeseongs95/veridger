// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The token format of the host attestation (ATT-001..ATT-008, ATT-035, ATT-036; version 4 carries the arguments digest and the id of the signing host key). */
class AttestationTokenTest {

    /** The digest of the arguments object {@code {}}: SHA-256 of the two characters. */
    private static final String EMPTY_ARGUMENTS = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a";
    private static final String OTHER_ARGUMENTS = ArgumentsDigest.of(Map.of("a", 1));
    /** The fingerprint of a host key (any 64 lower-case hex characters make a key id). */
    private static final String KEY_ID = "0123456789abcdef".repeat(4);
    private static final String OTHER_KEY_ID = "fedcba9876543210".repeat(4);

    private static final AttestationClaims CLAIMS =
            new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID);

    private static KeyPair newKeyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static AttestationException.Reason reasonOf(Runnable action) {
        try {
            action.run();
        } catch (AttestationException failure) {
            return failure.reason();
        }
        throw new AssertionError("the action did not fail");
    }

    @Test
    @DisplayName("ATT-001 a signed token has the text ala5.<client version>.<author>.<tool>.<operation key>.<arguments digest>.<issued at>.<key id>.<signature> and parses back to the same claims (OPK-015: the fourth part is the operation key; CMP-01: the second part is the version of the build)")
    void roundTrip() {
        KeyPair pair = newKeyPair();
        AttestationToken token = AttestationToken.sign(CLAIMS, pair.getPrivate());
        String text = token.text();
        String[] parts = text.split("\\.", -1);
        assertThat(parts).hasSize(9);
        assertThat(parts[0]).isEqualTo("ala5");
        assertThat(decode(parts[1])).isEqualTo(ProductVersion.current().text());
        assertThat(decode(parts[2])).isEqualTo("claude:s1");
        assertThat(decode(parts[3])).isEqualTo("ledger_save");
        assertThat(decode(parts[4])).isEqualTo("r1");
        assertThat(parts[5]).isEqualTo(EMPTY_ARGUMENTS).matches("[0-9a-f]{64}");
        assertThat(parts[6]).isEqualTo("1700000000");
        assertThat(parts[7]).isEqualTo(KEY_ID);
        assertThat(Base64.getUrlDecoder().decode(parts[8])).hasSize(64);
        AttestationToken parsed = AttestationToken.parse(text);
        assertThat(parsed.claims()).isEqualTo(CLAIMS);
        assertThat(parsed.text()).isEqualTo(text);
        parsed.verify(pair.getPublic());
    }

    @Test
    @DisplayName("OPK-015 an operation key of any content (dots, spaces, line feeds, non-ASCII, 128 characters) is the fourth token part, round trips and verifies; the signed bytes carry it length-prefixed")
    void operationKeyRoundTrip() {
        KeyPair pair = newKeyPair();
        for (String key : List.of("a.b.c", "with space", "line\nfeed", "작업-키/1", "k".repeat(128), "")) {
            AttestationClaims claims = new AttestationClaims("claude:s1", "ledger_save", key, EMPTY_ARGUMENTS, 1_700_000_000L, KEY_ID);
            String text = AttestationToken.sign(claims, pair.getPrivate()).text();
            String[] parts = text.split("\\.", -1);
            assertThat(parts).hasSize(9);
            assertThat(decode(parts[4])).isEqualTo(key);
            AttestationToken parsed = AttestationToken.parse(text);
            assertThat(parsed.claims().operationKey()).isEqualTo(key);
            assertThat(parsed.claims()).isEqualTo(claims);
            parsed.verify(pair.getPublic());
            int length = key.getBytes(StandardCharsets.UTF_8).length;
            assertThat(text(claims.signedBytes())).contains("\n" + length + ":" + key + "\n64:");
        }
    }

    private static String decode(String part) {
        return text(Base64.getUrlDecoder().decode(part));
    }

    private static String text(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString();
    }

    @Test
    @DisplayName("ATT-002 the signature verifies with the key of the signer and with no other key")
    void verifiesOnlyWithTheSignersKey() {
        KeyPair signer = newKeyPair();
        KeyPair other = newKeyPair();
        AttestationToken token = AttestationToken.parse(AttestationToken.sign(CLAIMS, signer.getPrivate()).text());
        token.verify(signer.getPublic());
        assertThat(reasonOf(() -> token.verify(other.getPublic()))).isEqualTo(AttestationException.Reason.SIGNATURE_INVALID);
    }

    static Stream<AttestationClaims> tampered() {
        return Stream.of(
                new AttestationClaims("claude:s2", CLAIMS.tool(), CLAIMS.operationKey(), EMPTY_ARGUMENTS, CLAIMS.issuedAt(), KEY_ID),
                new AttestationClaims(CLAIMS.author(), "ledger_link", CLAIMS.operationKey(), EMPTY_ARGUMENTS, CLAIMS.issuedAt(), KEY_ID),
                new AttestationClaims(CLAIMS.author(), CLAIMS.tool(), "r2", EMPTY_ARGUMENTS, CLAIMS.issuedAt(), KEY_ID),
                new AttestationClaims(CLAIMS.author(), CLAIMS.tool(), "", EMPTY_ARGUMENTS, CLAIMS.issuedAt(), KEY_ID),
                new AttestationClaims(CLAIMS.author(), CLAIMS.tool(), CLAIMS.operationKey(), OTHER_ARGUMENTS, CLAIMS.issuedAt(), KEY_ID),
                new AttestationClaims(CLAIMS.author(), CLAIMS.tool(), CLAIMS.operationKey(), EMPTY_ARGUMENTS, CLAIMS.issuedAt() + 1, KEY_ID),
                new AttestationClaims(CLAIMS.author(), CLAIMS.tool(), CLAIMS.operationKey(), EMPTY_ARGUMENTS, CLAIMS.issuedAt(), OTHER_KEY_ID),
                new AttestationClaims(CLAIMS.author(), CLAIMS.tool(), CLAIMS.operationKey(), EMPTY_ARGUMENTS, CLAIMS.issuedAt(), KEY_ID,
                        otherVersion()));
    }

    /** A version that is not the one of the build (the minor version one higher). */
    private static String otherVersion() {
        ProductVersion current = ProductVersion.current();
        return new ProductVersion(current.major(), current.minor() + 1, current.patch()).text();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tampered")
    @DisplayName("ATT-003 and ATT-035 a token whose author, tool, operation key, arguments digest, time, key id or client version (CMP-01) was changed after signing is SIGNATURE_INVALID")
    void changedClaimsInvalidateTheSignature(AttestationClaims changed) {
        KeyPair pair = newKeyPair();
        String signature = AttestationToken.sign(CLAIMS, pair.getPrivate()).text().split("\\.", -1)[8];
        String forged = String.join(".", "ala5", encode(changed.clientVersion()), encode(changed.author()), encode(changed.tool()),
                encode(changed.operationKey()), changed.argumentsDigest(), Long.toString(changed.issuedAt()),
                changed.keyId(), signature);
        AttestationToken token = AttestationToken.parse(forged);
        assertThat(token.claims()).isEqualTo(changed);
        assertThat(reasonOf(() -> token.verify(pair.getPublic()))).isEqualTo(AttestationException.Reason.SIGNATURE_INVALID);
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("ATT-004 the signed bytes are fixed: domain line, length-prefixed client version, author, tool, operation key, arguments digest and key id, epoch seconds")
    void signedBytesAreFixed() {
        String version = CLAIMS.clientVersion();
        assertThat(text(CLAIMS.signedBytes())).isEqualTo("veridger-mcp/attestation/v5\n" + version.length() + ":" + version
                + "\n9:claude:s1\n11:ledger_save\n2:r1\n64:" + EMPTY_ARGUMENTS + "\n64:" + KEY_ID + "\n1700000000\n");
    }

    @Test
    @DisplayName("ATT-005 moving characters between fields, or hiding a field boundary in a value, never gives the same signed bytes")
    void encodingIsUnambiguous() {
        List<AttestationClaims> all = List.of(
                new AttestationClaims("ab", "c", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "bc", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("", "abc", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a\n1:b", "", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "1:b\n", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "", "1:b\n", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 10, KEY_ID),
                new AttestationClaims("a", "b", "c", OTHER_ARGUMENTS, 10, KEY_ID));
        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                assertThat(all.get(i).signedBytes()).as("%s vs %s", all.get(i), all.get(j))
                        .isNotEqualTo(all.get(j).signedBytes());
            }
        }
    }

    @Test
    @DisplayName("ATT-006 an empty operation key and an empty author are empty parts and round trip; non-ASCII values round trip")
    void emptyAndNonAsciiValues() {
        KeyPair pair = newKeyPair();
        for (AttestationClaims claims : List.of(
                new AttestationClaims("claude:s1", "ledger_whoami", "", EMPTY_ARGUMENTS, 0, KEY_ID),
                new AttestationClaims("", "", "", OTHER_ARGUMENTS, 5, KEY_ID),
                new AttestationClaims("claude:세션-1", "ledger_저장", "요청", EMPTY_ARGUMENTS, 1_900_000_000L, KEY_ID))) {
            AttestationToken parsed = AttestationToken.parse(AttestationToken.sign(claims, pair.getPrivate()).text());
            assertThat(parsed.claims()).isEqualTo(claims);
            parsed.verify(pair.getPublic());
        }
    }

    @ParameterizedTest
    @MethodSource("badDigests")
    @DisplayName("ATT-007 claims with an arguments digest that is not 64 lower-case hex characters cannot be made")
    void digestFormatIsChecked(String digest) {
        assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", digest, 1, KEY_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<String> badDigests() {
        return Stream.of("", "abc", EMPTY_ARGUMENTS.toUpperCase(), EMPTY_ARGUMENTS.substring(1), EMPTY_ARGUMENTS + "0",
                "g" + EMPTY_ARGUMENTS.substring(1), " " + EMPTY_ARGUMENTS.substring(1));
    }

    @Test
    @DisplayName("ATT-007 claims with a key id that is not the 64 lower-case hex characters of a fingerprint cannot be made")
    void keyIdFormatIsChecked() {
        for (String keyId : List.of("", "abc", KEY_ID.toUpperCase(), KEY_ID.substring(1), KEY_ID + "0", "g" + KEY_ID.substring(1))) {
            assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 1, keyId))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<String> malformed() {
        String valid = AttestationToken.sign(CLAIMS, newKeyPair().getPrivate()).text();
        String[] parts = valid.split("\\.", -1);
        String signature = parts[8];
        String rest = valid.substring("ala5.".length());
        return Stream.of(
                "",
                "claude:abc",
                "ala5",
                "ala5.a.b.c.d.e.f.g",
                valid + ".extra",
                "ala4." + rest,
                "ala6." + rest,
                "ALA5." + rest,
                "pgla2." + rest,
                // the version 4 text (no client version): eight parts
                String.join(".", "ala4", parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], signature),
                token(parts, 1, encode("15.0")),
                token(parts, 1, encode("v15.0.0")),
                token(parts, 1, encode("15.0.0-rc.1")),
                token(parts, 1, encode("015.0.0")),
                token(parts, 1, ""),
                token(parts, 2, "a*"),
                token(parts, 2, parts[2] + "="),
                token(parts, 2, "/w"),
                token(parts, 2, "gA"),
                // base64url that decodes, but is not the canonical text of its bytes (padding, stray trailing bits)
                token(parts, 2, "QQ=="),
                token(parts, 2, "QR"),
                token(parts, 5, parts[5].toUpperCase()),
                token(parts, 5, parts[5].substring(1)),
                token(parts, 5, parts[5] + "0"),
                token(parts, 5, ""),
                token(parts, 6, "-1"),
                token(parts, 6, "01"),
                token(parts, 6, "1e3"),
                token(parts, 6, ""),
                token(parts, 6, "1234567890123456"),
                token(parts, 7, ""),
                token(parts, 7, parts[7].toUpperCase()),
                token(parts, 7, parts[7].substring(1)),
                token(parts, 7, parts[7] + "0"),
                token(parts, 8, signature.substring(0, signature.length() - 2)),
                token(parts, 8, signature + "AA"),
                token(parts, 8, ""),
                valid + "x".repeat(2100));
    }

    /** The parts of a valid token with one part replaced. */
    private static String token(String[] parts, int index, String replacement) {
        String[] changed = parts.clone();
        changed[index] = replacement;
        return String.join(".", changed);
    }

    @ParameterizedTest
    @MethodSource("malformed")
    @DisplayName("ATT-007 text that is not a canonical token (wrong shape, older or later format, bad encoding, a client version that is no MAJOR.MINOR.PATCH, bad digest, bad time, bad key id, bad sizes) is MALFORMED")
    void malformedTextIsRefused(String text) {
        assertThat(reasonOf(() -> AttestationToken.parse(text))).isEqualTo(AttestationException.Reason.MALFORMED);
    }

    @Test
    @DisplayName("ATT-007 no text at all (null) is MALFORMED")
    void nullIsRefused() {
        assertThat(reasonOf(() -> AttestationToken.parse(null))).isEqualTo(AttestationException.Reason.MALFORMED);
    }

    @Test
    @DisplayName("ATT-007 bytes that are not UTF-8 in the author part are MALFORMED")
    void authorMustBeUtf8() {
        String signature = AttestationToken.sign(CLAIMS, newKeyPair().getPrivate()).text().split("\\.", -1)[8];
        String notUtf8 = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {(byte) 0xC3, (byte) 0x28});
        String text = String.join(".", "ala5", encode(CLAIMS.clientVersion()), notUtf8, encode("ledger_save"), encode("r1"), EMPTY_ARGUMENTS, "1", KEY_ID,
                signature);
        assertThat(reasonOf(() -> AttestationToken.parse(text))).isEqualTo(AttestationException.Reason.MALFORMED);
    }

    @Test
    @DisplayName("PCS-040 a text of an earlier version (pgla1 without an arguments digest, ala3 without a key id) is not of the format: MALFORMED like any other text, and never accepted")
    void earlierVersionsAreMalformed() {
        String signature = AttestationToken.sign(CLAIMS, newKeyPair().getPrivate()).text().split("\\.", -1)[8];
        String versionOne = String.join(".", "pgla1", encode("claude:s1"), encode("ledger_save"), encode("r1"),
                "1700000000", signature);
        String versionThree = String.join(".", "ala3", encode("claude:s1"), encode("ledger_save"), encode("r1"),
                EMPTY_ARGUMENTS, "1700000000", signature);
        assertThat(reasonOf(() -> AttestationToken.parse(versionOne))).isEqualTo(AttestationException.Reason.MALFORMED);
        assertThat(reasonOf(() -> AttestationToken.parse(versionThree))).isEqualTo(AttestationException.Reason.MALFORMED);
        assertThat(reasonOf(() -> AttestationToken.parse("pgla1."))).isEqualTo(AttestationException.Reason.MALFORMED);
    }

    @Test
    @DisplayName("ATT-002 a key that is no Ed25519 key cannot sign a token, and a token checked with such a key is SIGNATURE_INVALID")
    void aKeyOfAnotherAlgorithmIsRefused() throws NoSuchAlgorithmException {
        KeyPair rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        AttestationToken token = AttestationToken.sign(CLAIMS, newKeyPair().getPrivate());

        assertThatThrownBy(() -> AttestationToken.sign(CLAIMS, rsa.getPrivate())).isInstanceOf(IllegalArgumentException.class);
        assertThat(reasonOf(() -> token.verify(rsa.getPublic()))).isEqualTo(AttestationException.Reason.SIGNATURE_INVALID);
    }

    @Test
    @DisplayName("ATT-007 claims with a time before the epoch cannot be made")
    void aNegativeTimeIsRefused() {
        assertThatThrownBy(() -> new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, -1, KEY_ID))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("ATT-008 toString shows the claims and neither the signature nor the text of the token")
    void toStringHidesTheSignature() {
        AttestationToken token = AttestationToken.sign(CLAIMS, newKeyPair().getPrivate());
        String signature = token.text().split("\\.", -1)[8];
        assertThat(token.toString()).contains("claude:s1").doesNotContain(signature).doesNotContain(token.text());
        assertThatThrownBy(() -> AttestationToken.parse("ala5.x")).hasMessageNotContaining("ala5.x");
    }
}
