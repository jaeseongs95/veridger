// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The key of a test case: its test reference in NFC without control characters. */
@VeridgerKind("UNIT")
class TestCaseKeyTest {

    private static ValidationReason reasonOf(Runnable call) {
        ValidationException caught = catchThrowableOfType(ValidationException.class, call::run);
        assertThat(caught).isNotNull();
        return caught.issues().getFirst().reason();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2214")
    void theConstructorTakesOnlyNormalizedTextAndALedgerIdIsFoundInAText() {
        // the last one is decomposed: an e and a combining acute accent are not NFC
        for (String notNormalized : new @Nullable String[] {null, "", " padded ", "te\u0301st"}) {
            assertThatThrownBy(() -> new TestCaseKey(notNormalized)).as("%s", notNormalized)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        assertThat(TestCaseKey.namesLedgerId(null)).isFalse();
        assertThat(TestCaseKey.namesLedgerId("plain.Suite.case()")).isFalse();
        assertThat(TestCaseKey.namesLedgerId("refers to ACME-I-0042")).isTrue();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8420")
    void theConstructorRefusesWhatOfRefuses() {
        // a control character, a bidirectional control, a line break and a key over the limit are refused by the constructor too
        String overLimit = "k".repeat(TestCaseKey.MAX_BYTES + 1);
        for (String refused : new String[] {"a\u0001b", "a\u202Eb", "a\nb", overLimit}) {
            assertThatThrownBy(() -> new TestCaseKey(refused)).as("%s", refused).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new TestCaseKey("k".repeat(TestCaseKey.MAX_BYTES)).value()).hasSize(TestCaseKey.MAX_BYTES);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8429")
    @DisplayName("the constructor refuses a key without a visible glyph and one that names a ledger id, as of does")
    void theConstructorRefusesWhatShowsNothingOrNamesALedgerId() {
        for (String refused : new String[] {"\u0301", "\uD834\uDD59", "ACME-I-0042", "PG_LEDGER_MCP-TC-UNIT-0001"}) {
            assertThatThrownBy(() -> new TestCaseKey(refused)).as("%s", refused).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2201")
    @DisplayName("TCM-DOM-02 a case key is trimmed and put in NFC, and its hash is the SHA-256 of the normalized key")
    void keyNormalized() {
        TestCaseKey decomposed = TestCaseKey.of("  com.acme.CaféTest#ok  ", "cases[0].key");
        assertThat(decomposed.value()).isEqualTo("com.acme.CaféTest#ok");
        assertThat(decomposed.hash()).isEqualTo(TestCaseKey.of("com.acme.CaféTest#ok", "k").hash()).hasSize(64);
        assertThatThrownBy(() -> new TestCaseKey(" spaced ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2203")
    @DisplayName("TCM-DOM-03 a case key over 512 bytes of UTF-8, blank, with a control or bidi character or a ledger id is refused")
    void keyRefused() {
        assertThat(TestCaseKey.of("가".repeat(170), "k").value()).hasSize(170);
        assertThat(reasonOf(() -> TestCaseKey.of("가".repeat(171), "k"))).isEqualTo(ValidationReason.TEST_KEY_TOO_LONG);
        assertThat(reasonOf(() -> TestCaseKey.of("   ", "k"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseKey.of(null, "k"))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reasonOf(() -> TestCaseKey.of("a\tb", "k"))).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        for (String bad : List.of("VDG-T-0001 passes", "covers PG_LEDGER-S-12", "x(VDG-TC-000001)",
                "x(VDG-TC-UNIT-0001)", "VDG-VER-3", "test_ACME-I-0001")) {
            assertThat(reasonOf(() -> TestCaseKey.of(bad, "k"))).as(bad).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);
        }
        assertThat(TestCaseKey.of("aVDG-T-0001", "k").value()).isEqualTo("aVDG-T-0001");
        assertThat(TestCaseKey.of("VDG-T-first", "k").value()).isEqualTo("VDG-T-first");
        assertThat(TestCaseKey.namesLedgerId("see VDG-ADR-7")).isTrue();
        assertThat(TestCaseKey.namesLedgerId("see APP-TC-SEC-0042")).isTrue();
        assertThat(TestCaseKey.withoutLedgerIds("covers APP-TC-SEC-0042 and VDG-TC-000001"))
                .isEqualTo("covers [id] and [id]");
        assertThat(TestCaseKey.withoutLedgerIds("test_ACME-I-0001, test-ACME-I-0001 and testACME-I-0001"))
                .as("an underscore is a boundary as a hyphen is, a letter is none")
                .isEqualTo("test_[id], test-[id] and testACME-I-0001");
        for (String longer : List.of("FOO_BAR_BAZ_QUX_1234567890_ABCDEFGHIJ-I-0001", "A".repeat(33) + "_B-I-0001")) {
            assertThat(TestCaseKey.withoutLedgerIds(longer)).as("a prefix over 32 characters is no id").isEqualTo(longer);
            assertThat(TestCaseKey.of(longer, "k").value()).isEqualTo(longer);
        }
    }
}
