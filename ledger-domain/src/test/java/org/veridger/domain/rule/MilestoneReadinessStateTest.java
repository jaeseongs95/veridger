// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The readiness of a milestone. */
@VeridgerKind("UNIT")
class MilestoneReadinessStateTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2151")
    @Test
    @DisplayName("Classifies EMPTY, READY_TO_CLOSE, and BLOCKED across the counts of the items")
    void classifiesAllReadinessBoundaries() {
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 0, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.EMPTY);

        // Closed work only -> READY_TO_CLOSE
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);

        // Open issue, spec, or task blocks readiness
        assertThat(MilestoneReadinessState.classify(2, 1, 0, 0, 0, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 1, 1, 0, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 1, 1, 0, 0))
                .isEqualTo(MilestoneReadinessState.BLOCKED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8069")
    @Test
    @DisplayName("an unmet test case or an unchecked record blocks a milestone, also one that has no items, and one with nothing to do "
            + "stays empty")
    void anUnmetTestCaseBlocks() {
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 0, 0)).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 1, 0)).isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 0, 1)).isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 0, 0, 1, 0)).isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 0, 0, 0, 1)).isEqualTo(MilestoneReadinessState.BLOCKED);
    }
}
