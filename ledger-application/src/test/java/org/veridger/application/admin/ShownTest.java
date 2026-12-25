// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ValidationReason;

@VeridgerKind("UNIT")
class ShownTest {

    static Stream<Arguments> differentValues() {
        return Stream.of(
                Arguments.of("an absent value and an empty text", new @Nullable Object[] {null}, new Object[] {""}),
                Arguments.of("an absent value and its mark as a text", new @Nullable Object[] {null}, new Object[] {"-"}),
                Arguments.of("the border between two texts", new Object[] {"ab", "c"}, new Object[] {"a", "bc"}),
                Arguments.of("a text that looks like two", new Object[] {"a1:b"}, new Object[] {"a", "b"}),
                Arguments.of("the border between two items", new Object[] {List.of("ab", "c")}, new Object[] {List.of("a", "bc")}),
                Arguments.of("an item and the value after the list", new Object[] {List.of("a", "b"), "c"},
                        new Object[] {List.of("a"), "b", "c"}),
                Arguments.of("no item and an empty item", new Object[] {List.of()}, new Object[] {List.of("")}),
                Arguments.of("the order of the items", new Object[] {List.of("a", "b")}, new Object[] {List.of("b", "a")}),
                Arguments.of("an absent value first or last", new @Nullable Object[] {null, "a"},
                        new @Nullable Object[] {"a", null}));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7879")
    @ParameterizedTest(name = "{0}")
    @MethodSource("differentValues")
    @DisplayName("Values that differ have different fingerprints, also when they differ only in what is absent or in where one value ends and the next one starts; the same values have the same one")
    void valuesThatDifferHaveDifferentFingerprints(String difference, @Nullable Object[] left, @Nullable Object[] right) {
        assertThat(Shown.of(left)).as(difference).isNotEqualTo(Shown.of(right));
        assertThat(Shown.of(left)).isEqualTo(Shown.of(Arrays.copyOf(left, left.length)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7880")
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("A save that carries no fingerprint is refused as incomplete")
    void aSaveWithoutAFingerprintIsRefused(@Nullable String shown) {
        assertThatThrownBy(() -> Shown.require(shown, Shown.of("a"), "session", "codex:1"))
                .satisfies(refusal("shown", ValidationReason.REQUIRED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7881")
    @Test
    @DisplayName("A save with the fingerprint of other values is refused with CHANGED_SINCE_READ, which names what was changed; the fingerprint of the values of now passes")
    void aSaveWithAnotherFingerprintIsRefused() {
        assertThatThrownBy(() -> Shown.require(Shown.of("a"), Shown.of("b"), "session", "codex:1"))
                .satisfies(failedWith(ConflictCode.CHANGED_SINCE_READ, "session", "codex:1"));
        assertThatCode(() -> Shown.require(Shown.of("b"), Shown.of("b"), "session", "codex:1")).doesNotThrowAnyException();
    }
}
