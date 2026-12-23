// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The identity of the owner at a sign-in provider. */
@VeridgerKind("UNIT")
class OwnerIdentityTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5905")
    @Test
    @DisplayName("an owner identity is 1 to 300 characters with a visible glyph and without control or format characters, kept as it is")
    void theIdentity() {
        String astral = "\uD83D\uDE80";
        String hangulFiller = Character.toString(0x3164);
        String brailleBlank = Character.toString(0x2800);
        for (String value : new String[] {"a", " a ", "x".repeat(OwnerIdentity.MAX_LENGTH), "https://issuer|sub-1", "가",
                astral.repeat(OwnerIdentity.MAX_LENGTH)}) {
            assertThat(OwnerIdentity.of(value).value()).isEqualTo(value);
        }
        for (String other : new @Nullable String[] {null, "", "   ", "x".repeat(OwnerIdentity.MAX_LENGTH + 1), "a\nb", "a\u0000", "\u007f",
                "\u202Eadmin", "ad\u200Bmin", "\uFEFFadmin", hangulFiller + hangulFiller, "\u00A0" + brailleBlank,
                astral.repeat(OwnerIdentity.MAX_LENGTH + 1)}) {
            assertThatThrownBy(() -> OwnerIdentity.of(other)).as("%s", other).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("an owner identity is 1 to 300 characters with a visible glyph and without control or format characters");
        }
    }
}
