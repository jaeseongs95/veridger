// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The phases of a work rule. */
class WorkRulePhaseTest {

    private static void assertPhasesRequired(ValidationException e) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo("phases");
        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.phaseValidationAndDecodeBoundaries()")
    @DisplayName("WorkRulePhase rejects null/empty/blank inputs and normalizes blank CSV slots in decode")
    void phaseValidationAndDecodeBoundaries() {
        for (List<@Nullable WorkRulePhase> phases : Arrays.<@Nullable List<@Nullable WorkRulePhase>>asList(null, List.of(),
                Arrays.asList(WorkRulePhase.GENERAL, null))) {
            assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(phases)).as("%s", phases)
                    .isInstanceOfSatisfying(ValidationException.class, WorkRulePhaseTest::assertPhasesRequired);
        }
        for (List<@Nullable String> raw : Arrays.<@Nullable List<@Nullable String>>asList(null, List.of())) {
            assertThatThrownBy(() -> WorkRulePhase.parseRequired(raw)).as("%s", raw)
                    .isInstanceOfSatisfying(ValidationException.class, WorkRulePhaseTest::assertPhasesRequired);
        }
        for (String encoded : new @Nullable String[] {null, "   "}) {
            assertThatThrownBy(() -> WorkRulePhase.decode(encoded)).as("%s", encoded)
                    .isInstanceOfSatisfying(ValidationException.class, WorkRulePhaseTest::assertPhasesRequired);
        }
        assertThat(WorkRulePhase.decode("BEFORE_RELEASE, , GENERAL,"))
                .containsExactly(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_RELEASE);
    }
}
