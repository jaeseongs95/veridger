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
    @DisplayName("Classifies EMPTY, READY_TO_CLOSE, and BLOCKED across item and criterion boundaries")
    void classifiesAllReadinessBoundaries() {
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 0, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.EMPTY);

        // Closed work only, no criteria -> READY_TO_CLOSE
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        // Criteria only, all met -> READY_TO_CLOSE
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 0, 0, 2, 2))
                .isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);

        // Open issue, spec, or task blocks readiness
        assertThat(MilestoneReadinessState.classify(2, 1, 0, 0, 0, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 1, 1, 0, 0, 0, 0))
                .isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 1, 1, 0, 0))
                .isEqualTo(MilestoneReadinessState.BLOCKED);

        // Unmet / remaining criterion (e.g., PLANNED/ACTIVE/UNKNOWN) blocks readiness even when open items == 0
        assertThat(MilestoneReadinessState.classify(1, 0, 0, 0, 0, 0, 2, 1))
                .isEqualTo(MilestoneReadinessState.BLOCKED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8069")
    @Test
    @DisplayName("an unmet test case blocks a milestone whose work and criteria are done, and an empty milestone stays empty")
    void anUnmetTestCaseBlocks() {
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 1, 1, 0)).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        assertThat(MilestoneReadinessState.classify(2, 0, 1, 0, 3, 0, 1, 1, 1)).isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(MilestoneReadinessState.classify(0, 0, 0, 0, 0, 0, 0, 0, 1)).isEqualTo(MilestoneReadinessState.EMPTY);
    }
}
