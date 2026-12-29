// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class BuildPropertiesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8159")
    @Test
    @DisplayName("an integer of at least 1 is taken")
    void aPositiveIntegerIsTaken() {
        assertThat(BuildProperties.positiveInt("p", "1")).isEqualTo(1);
        assertThat(BuildProperties.positiveInt("p", "2147483647")).isEqualTo(Integer.MAX_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8160")
    @Test
    @DisplayName("a text that is no integer, or one out of range, fails with the name and the value and keeps the parse failure as the cause")
    void aTextThatIsNoIntegerKeepsTheCause() {
        for (String value : new String[] {"", "two", "1.5", "2147483648"}) {
            assertThatThrownBy(() -> BuildProperties.positiveInt("ledger.test.forks", value)).as(value)
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ledger.test.forks")
                    .hasMessageContaining("'" + value + "'").hasCauseInstanceOf(NumberFormatException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8161")
    @Test
    @DisplayName("an integer below 1 fails with the name and the value")
    void anIntegerBelowOneFails() {
        for (String value : new String[] {"0", "-1"}) {
            assertThatThrownBy(() -> BuildProperties.positiveInt("ledger.test.forks", value)).as(value)
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at least 1, but is '" + value + "'").hasNoCause();
        }
    }
}
