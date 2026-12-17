// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.attestation.AttestationFixtures.EMPTY_ARGUMENTS;
import static org.veridger.attestation.AttestationFixtures.KEY_ID;
import static org.veridger.attestation.AttestationFixtures.utf8;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.attestation.AttestationClaims.Field;

/**
 * The claims of a host attestation: what may be claimed (ATT-007, CMP-01), the bytes that are signed (ATT-004, ATT-005) and the
 * answer which bound field of a call differs (ATT-050, ATT-051, OPK-015).
 */
class AttestationClaimsTest {

    private static final String DIGEST = ArgumentsDigest.of(Map.of("a", 1));
    private static final String OTHER_DIGEST = ArgumentsDigest.of(Map.of("a", 2));
    private static final AttestationClaims CLAIMS = new AttestationClaims("claude:s1", "ledger_save", "r1", DIGEST, 1_700_000_000L,
            KEY_ID);

    static Stream<String> badDigests() {
        return Stream.of("", "abc", EMPTY_ARGUMENTS.toUpperCase(java.util.Locale.ROOT), EMPTY_ARGUMENTS.substring(1),
                EMPTY_ARGUMENTS + "0", "g" + EMPTY_ARGUMENTS.substring(1), " " + EMPTY_ARGUMENTS.substring(1));
    }

    @ParameterizedTest
    @MethodSource("badDigests")
    @VeridgerCase(testRef = "org.veridger.attestation.AttestationTokenTest.digestFormatIsChecked(String)")
    @DisplayName("ATT-007 claims with an arguments digest that is not 64 lower-case hex characters cannot be made")
    void anArgumentsDigestIs64LowerCaseHex(String digest) {
        assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", digest, 1, KEY_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.AttestationTokenTest.keyIdFormatIsChecked()")
    @DisplayName("ATT-007 claims with a key id that is not the 64 lower-case hex characters of a fingerprint cannot be made")
    void aKeyIdIs64LowerCaseHex() {
        for (String keyId : List.of("", "abc", KEY_ID.toUpperCase(java.util.Locale.ROOT), KEY_ID.substring(1), KEY_ID + "0",
                "g" + KEY_ID.substring(1))) {
            assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 1, keyId)).as(keyId)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 1, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.AttestationTokenTest.aNegativeTimeIsRefused()")
    @DisplayName("ATT-007 claims with a time before the epoch cannot be made; the epoch itself can")
    void aTimeBeforeTheEpochIsRefused() {
        assertThatThrownBy(() -> new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, -1, KEY_ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AttestationClaims("claude:s1", "ledger_save", "r1", EMPTY_ARGUMENTS, 0, KEY_ID).issuedAt()).isZero();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ProductVersionTest.claimsCarryAVersion()")
    @DisplayName("CMP-01 claims whose client version is no MAJOR.MINOR.PATCH cannot be made; the short form takes the version of the build")
    void theClientVersionIsAVersion() {
        for (String bad : List.of("", "15.0", "v15.0.0", "15.0.0-rc.1")) {
            assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID, bad)).as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID).clientVersion()).isEqualTo(ProductVersion.current().text());
        assertThat(new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID, "16.0.1").clientVersion()).isEqualTo("16.0.1");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.claimsCarryTheOperationKey()")
    @DisplayName("OPK-015 the claims carry the operation key as given, any text and the empty text, and none at all is refused by name")
    void theOperationKeyIsCarriedAsGiven() {
        String key = "op-key 한글/with.dots and spaces";

        assertThat(new AttestationClaims("claude:s1", "ledger_save", key, DIGEST, 1L, KEY_ID).operationKey()).isEqualTo(key);
        assertThat(new AttestationClaims("claude:s1", "ledger_save", "", DIGEST, 1L, KEY_ID).operationKey()).isEmpty();
        assertThatThrownBy(() -> new AttestationClaims("claude:s1", "ledger_save", null, DIGEST, 1L, KEY_ID))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("operationKey");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.AttestationTokenTest.signedBytesAreFixed()")
    @DisplayName("ATT-004 the signed bytes are fixed: domain line, length-prefixed client version, author, tool, operation key, "
            + "arguments digest and key id, epoch seconds")
    void theSignedBytesAreFixed() {
        String version = CLAIMS.clientVersion();
        String operationKey = "작업/1";
        AttestationClaims nonAscii = new AttestationClaims("claude:s1", "ledger_save", operationKey, DIGEST, 7, KEY_ID, "16.0.1");

        assertThat(utf8(CLAIMS.signedBytes())).isEqualTo("veridger-mcp/attestation/v5\n" + version.length() + ":" + version
                + "\n9:claude:s1\n11:ledger_save\n2:r1\n64:" + DIGEST + "\n64:" + KEY_ID + "\n1700000000\n");
        // the length is the number of UTF-8 bytes, not of characters
        assertThat(utf8(nonAscii.signedBytes())).contains("\n8:" + operationKey + "\n").startsWith("veridger-mcp/attestation/v5\n6:16.0.1\n");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.AttestationTokenTest.encodingIsUnambiguous()")
    @DisplayName("ATT-005 moving characters between fields, or hiding a field boundary in a value, never gives the same signed bytes")
    void theSignedBytesAreUnambiguous() {
        List<AttestationClaims> all = List.of(
                new AttestationClaims("ab", "c", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "bc", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("", "abc", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a\n1:b", "", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "1:b\n", "", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "", "1:b\n", EMPTY_ARGUMENTS, 1, KEY_ID),
                new AttestationClaims("a", "b", "c", EMPTY_ARGUMENTS, 10, KEY_ID),
                new AttestationClaims("a", "b", "c", DIGEST, 10, KEY_ID),
                new AttestationClaims("a", "b", "c", DIGEST, 10, AttestationFixtures.OTHER_KEY_ID),
                new AttestationClaims("a", "b", "c", DIGEST, 10, KEY_ID, "16.0.1"));

        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                assertThat(all.get(i).signedBytes()).as("%s vs %s", all.get(i), all.get(j)).isNotEqualTo(all.get(j).signedBytes());
            }
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.firstMismatch()")
    @DisplayName("ATT-050 the claims name the first bound field that differs from the call, in the order tool, operation key, arguments; "
            + "an absent tool or digest never matches")
    void theFirstMismatchIsNamedInTheOrderToolOperationKeyArguments() {
        assertThat(CLAIMS.firstMismatch("ledger_save", "r1", DIGEST)).isEmpty();
        assertThat(CLAIMS.firstMismatch("ledger_link", "r1", DIGEST)).hasValue(Field.TOOL);
        assertThat(CLAIMS.firstMismatch("ledger_save", "r2", DIGEST)).hasValue(Field.OPERATION_KEY);
        assertThat(CLAIMS.firstMismatch("ledger_save", "R1", DIGEST)).hasValue(Field.OPERATION_KEY);
        assertThat(CLAIMS.firstMismatch("ledger_save", "r1", OTHER_DIGEST)).hasValue(Field.ARGUMENTS);
        assertThat(CLAIMS.firstMismatch("ledger_link", "r2", OTHER_DIGEST)).hasValue(Field.TOOL);
        assertThat(CLAIMS.firstMismatch("ledger_save", "r2", OTHER_DIGEST)).hasValue(Field.OPERATION_KEY);
        assertThat(CLAIMS.firstMismatch(null, "r1", DIGEST)).hasValue(Field.TOOL);
        assertThat(CLAIMS.firstMismatch("ledger_save", "r1", null)).hasValue(Field.ARGUMENTS);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.callWithoutOperationKey()")
    @DisplayName("ATT-050 a call without an operation key matches claims whose operation key is empty, and only those")
    void aCallWithoutAnOperationKeyMatchesAnEmptyOne() {
        AttestationClaims whoami = new AttestationClaims("claude:s1", "ledger_whoami", "", DIGEST, 1L, KEY_ID);

        assertThat(whoami.firstMismatch("ledger_whoami", null, DIGEST)).isEmpty();
        assertThat(whoami.firstMismatch("ledger_whoami", "", DIGEST)).isEmpty();
        assertThat(whoami.firstMismatch("ledger_whoami", "r1", DIGEST)).hasValue(Field.OPERATION_KEY);
        assertThat(CLAIMS.firstMismatch("ledger_save", null, DIGEST)).hasValue(Field.OPERATION_KEY);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.attachmentToolClaim()")
    @DisplayName("ATT-050 ATA-021 a claim for an attachment tool carries its hyphenated name and an empty operation key, and matches "
            + "only that tool")
    void anAttachmentToolClaimMatchesOnlyThatTool() {
        AttestationClaims chunk = new AttestationClaims("claude:s1", "artifact-chunk", "", DIGEST, 1L, KEY_ID);

        assertThat(chunk.firstMismatch("artifact-chunk", null, DIGEST)).isEmpty();
        assertThat(chunk.firstMismatch("artifact-chunk", "", DIGEST)).isEmpty();
        assertThat(chunk.firstMismatch("artifact-chunk", "r1", DIGEST)).hasValue(Field.OPERATION_KEY);
        assertThat(chunk.firstMismatch("artifact-finish", null, DIGEST)).hasValue(Field.TOOL);
        assertThat(chunk.firstMismatch("ledger_artifact-chunk", null, DIGEST)).hasValue(Field.TOOL);
        assertThat(chunk.firstMismatch("artifact-chunk", null, OTHER_DIGEST)).hasValue(Field.ARGUMENTS);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.fieldTokens()")
    @DisplayName("ATT-051 OPK-015 the fields are tool, operation key, arguments in that order, with the contract tokens tool, "
            + "operationKey and arguments")
    void theFieldsAnswerTheirContractTokens() {
        assertThat(Field.values()).containsExactly(Field.TOOL, Field.OPERATION_KEY, Field.ARGUMENTS);
        assertThat(Stream.of(Field.values()).map(Field::token)).containsExactly("tool", "operationKey", "arguments");
    }
}
