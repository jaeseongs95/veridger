// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class HealthPollingTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8729")
    @Test
    @DisplayName("a wait between two health questions that is interrupted ends the polling as an interruption")
    void anInterruptedWaitEndsThePollingAsAnInterruption() {
        HealthPolling polling = new HealthPolling(HealthPolling::waits, Clock.systemUTC(), Duration.ofMinutes(1));
        // set before the wait, which then ends at once
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> polling.await(() -> Optional.of(new IOException("down"))))
                    .isInstanceOf(InterruptedException.class);
        } finally {
            assertThat(Thread.interrupted()).isFalse();
        }
    }
}
