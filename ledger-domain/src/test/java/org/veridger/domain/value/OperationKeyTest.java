// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.Expect;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** OPK-014, DOM-007: the operation key of a change and the keys derived from it. */
@VeridgerKind("UNIT")
class OperationKeyTest {

    private static ValidationIssue onlyIssue(LedgerException e) {
        assertThat(e).isInstanceOf(ValidationException.class);
        List<ValidationIssue> issues = ((ValidationException) e).issues();
        assertThat(issues).hasSize(1);
        return issues.getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7817")
    @Test
    @DisplayName("a key of invisible characters is blank and a key with a control or format character is refused; the key of a stored row is read as it is")
    void keysFollowTheVisibleTextPolicy() {
        for (String blank : List.of("\u00A0", Character.toString(0x3164))) {
            assertThat(onlyIssue(Expect.invalid(() -> OperationKey.parse(blank))).reason()).as(blank)
                    .isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
            assertThat(OperationKey.find(blank)).isEmpty();
        }
        for (String bad : List.of("\tkey", "ke\ny")) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> OperationKey.parse(bad)));
            assertThat(issue.path()).isEqualTo("operationKey");
            assertThat(issue.reason()).as(bad).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
            assertThat(OperationKey.find(bad)).isEmpty();
            assertThat(new OperationKey(bad).value()).isEqualTo(bad);
        }
        for (String bad : List.of("\t\n", "\u202E" + "k".repeat(200))) {
            assertThat(onlyIssue(Expect.invalid(() -> OperationKey.parse(bad))).reason())
                    .as("the character comes before the blank and the length").isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(OperationKey.parse(" key ").value()).isEqualTo(" key ");
    }

    @DisplayName("OPK-014 / DOM-007: operation key rules and derived keys: a derived key is deterministic, differs per index and per batch key, and is a UUID text of 36 characters")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2184")
    void dom007_opk014_operationKeyRulesAndDerivedKeys() {
        ValidationIssue required = onlyIssue(Expect.invalid(() -> OperationKey.parse(null)));
        assertThat(required.path()).isEqualTo("operationKey");
        assertThat(required.reason()).isEqualTo(ValidationReason.REQUIRED);
        for (String bad : List.of("", " ", "   ", "k".repeat(129), "k".repeat(1000), "\uD83D\uDE00".repeat(129))) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> OperationKey.parse(bad)));
            assertThat(issue.path()).as("path of '%s'", bad).isEqualTo("operationKey");
            assertThat(issue.reason()).isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
            assertThat(issue.reasonArgs()).containsExactly("1", "128");
            assertThatThrownBy(() -> new OperationKey(bad))
                    .satisfies(refusal("operationKey", ValidationReason.MUST_BE_CHARS_RANGE, "1", "128"));
            assertThat(OperationKey.find(bad)).as("find of '%s' throws nothing and finds nothing", bad).isEmpty();
        }
        assertThat(OperationKey.find(null)).isEmpty();
        assertThat(OperationKey.find("k".repeat(128))).hasValue(OperationKey.parse("k".repeat(128)));
        for (String ok : List.of("k", "k".repeat(128), "\uD83D\uDE00".repeat(128), "not-a-uuid", "1-1-1-1-1", "한글 키 01",
                UUID.randomUUID().toString())) {
            assertThat(OperationKey.parse(ok).value()).isEqualTo(ok);
            assertThat(OperationKey.parse(ok)).hasToString(ok);
        }
        assertThat(OperationKey.WIRE_NAME).isEqualTo("operationKey");
        OperationKey batch = OperationKey.parse(UUID.randomUUID().toString());
        assertThat(batch.derive(0)).isEqualTo(batch.derive(0));
        assertThat(batch.derive(0)).isNotEqualTo(batch.derive(1));
        OperationKey other = OperationKey.parse(UUID.randomUUID().toString());
        assertThat(batch.derive(0)).isNotEqualTo(other.derive(0));
        assertThat(OperationKey.parse("k".repeat(128)).derive(3).value()).hasSizeLessThanOrEqualTo(128);
        for (OperationKey key : List.of(batch, other, OperationKey.parse("k"), OperationKey.parse("k".repeat(128)))) {
            for (int index : new int[] {0, 1, 3}) {
                String derived = key.derive(index).value();
                assertThat(derived).as("derive(%d) of %s", index, key).hasSize(36);
                assertThat(UUID.fromString(derived)).as("a UUID text").hasToString(derived);
                assertThat(key.derive(index)).hasToString(derived);
            }
        }
    }
}
