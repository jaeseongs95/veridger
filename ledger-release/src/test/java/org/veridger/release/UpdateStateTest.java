// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class UpdateStateTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8092")
    @Test
    @DisplayName("the states that the updater and the admin web of another release know keep their words, and any other word is an unknown state")
    void theWordsOfTheStatesStay() {
        assertThat(Stream.of("IDLE", "STAGING", "PENDING", "SUCCEEDED", "ROLLED_BACK", "RECOVERY_REQUIRED", "FAILED")
                .map(UpdateState::parse)).containsExactly(UpdateState.IDLE, UpdateState.STAGING, UpdateState.PENDING,
                UpdateState.SUCCEEDED, UpdateState.ROLLED_BACK, UpdateState.RECOVERY_REQUIRED, UpdateState.FAILED);
        assertThat(Stream.of("UNKNOWN", "", " IDLE", "idle", "A_LATER_STATE").map(UpdateState::parse))
                .containsOnly(UpdateState.UNKNOWN);
        assertThat(UpdateState.parse(null)).isEqualTo(UpdateState.UNKNOWN);
    }
}
