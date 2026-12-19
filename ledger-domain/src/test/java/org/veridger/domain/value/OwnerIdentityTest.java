// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The identity of the owner at a sign-in provider. */
class OwnerIdentityTest {

    @Test
    @DisplayName("an owner identity is 1 to 300 characters without control characters, kept as it is")
    void theIdentity() {
        for (String value : new String[] {"a", " a ", "x".repeat(OwnerIdentity.MAX_LENGTH), "https://issuer|sub-1", "가"}) {
            assertThat(OwnerIdentity.of(value).value()).isEqualTo(value);
        }
        for (String other : new String[] {null, "", "   ", "x".repeat(OwnerIdentity.MAX_LENGTH + 1), "a\nb", "a\u0000", "\u007f"}) {
            assertThatThrownBy(() -> OwnerIdentity.of(other)).as("%s", other).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("an owner identity is 1 to 300 characters without control characters");
        }
    }
}
