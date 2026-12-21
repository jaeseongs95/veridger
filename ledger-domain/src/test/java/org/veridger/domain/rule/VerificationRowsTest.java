// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The status of a target of the verification view and the kinds of its rows. */
class VerificationRowsTest {

    @Test
    @DisplayName("no gap is a passed target; every gap is the status of its name")
    void theStatusOfAGap() {
        assertThat(VerificationTargetStatus.fromGap(null)).isEqualTo(VerificationTargetStatus.PASSED);
        for (VerificationGap gap : VerificationGap.values()) {
            assertThat(VerificationTargetStatus.fromGap(gap).name()).isEqualTo(gap.name());
        }
    }

    @Test
    @DisplayName("a row is a verification or a waiver by its exact wire value; anything else, in another case too, is no row kind")
    void theKindOfARow() {
        assertThat(VerificationRowKind.VERIFICATION.wireValue()).isEqualTo("verification");
        assertThat(VerificationRowKind.WAIVER.wireValue()).isEqualTo("waiver");
        for (VerificationRowKind kind : VerificationRowKind.values()) {
            assertThat(VerificationRowKind.fromWireValue(kind.wireValue())).contains(kind);
        }
        for (String other : new @Nullable String[] {null, "", "other", "WAIVER", " waiver"}) {
            assertThat(VerificationRowKind.fromWireValue(other)).as("%s", other).isEmpty();
        }
    }
}
