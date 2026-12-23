// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** VER-42: the id of a verification record. */
@VeridgerKind("UNIT")
class VerificationIdTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2258")
    @Test
    @DisplayName("VER-42: the id of a record is the project code, -VER- and its number zero-padded to at least 4 digits")
    void idOfANumber() {
        assertThat(VerificationId.of(ProjectCode.of("WEB"), 7).value()).isEqualTo("WEB-VER-0007");
        assertThat(VerificationId.of(ProjectCode.of("WEB"), 12345).value()).isEqualTo("WEB-VER-12345");
        assertThat(VerificationId.of("BOOK_2-VER-0001").value()).isEqualTo("BOOK_2-VER-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2259")
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "web-VER-0001", "WEB-VER-001", "WEB-V-0001", "WEB-VER-0001 ", "WEB-I-0001"})
    @DisplayName("VER-42: a missing id, a lower-case code, a short number, another kind or a trailing space is refused with VERIFICATION_ID_FORMAT")
    void malformedIds(String value) {
        assertThatThrownBy(() -> VerificationId.of(value)).isInstanceOfSatisfying(ValidationException.class,
                e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.VERIFICATION_ID_FORMAT));
    }
}
