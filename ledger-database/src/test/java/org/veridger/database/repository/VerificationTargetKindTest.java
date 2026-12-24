// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.DeliverableTarget;

/** Every target kind of a verification record has its own column. */
@VeridgerKind("UNIT")
class VerificationTargetKindTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7583")
    @Test
    @DisplayName("every DeliverableTarget maps to its fixed column")
    void everyTargetMapsToItsColumn() {
        assertThat(Arrays.stream(DeliverableTarget.values()).map(VerificationRepository::column))
                .containsExactlyInAnyOrder("issue_id", "spec_id", "task_id");
    }
}
