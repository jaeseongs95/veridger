// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The phases of a work rule. */
class WorkRulePhaseTest {

    private static void assertSingleReason(ValidationException e, String field, ValidationReason reason) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo(field);
        assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.phaseValidationAndDecodeBoundaries()")
    @DisplayName("WorkRulePhase rejects null/empty/blank inputs and normalizes blank CSV slots in decode")
    void phaseValidationAndDecodeBoundaries() {
        assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(List.of()))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(Arrays.asList(WorkRulePhase.GENERAL, null)))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRulePhase.parseRequired(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.parseRequired(List.of()))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRulePhase.decode(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.decode("   "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThat(WorkRulePhase.decode("BEFORE_RELEASE, , GENERAL,"))
                .containsExactly(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_RELEASE);
    }
}
