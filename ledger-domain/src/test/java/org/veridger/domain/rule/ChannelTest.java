// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** DOM-038: the channel that a change is made through. */
@VeridgerKind("UNIT")
class ChannelTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2146")
    @DisplayName("DOM-038 only the reviewer channel may verify")
    void channelMayVerify() {
        assertThat(Channel.REVIEWER.mayVerify()).isTrue();
        assertThat(Channel.AUTHOR.mayVerify()).isFalse();
    }
}
