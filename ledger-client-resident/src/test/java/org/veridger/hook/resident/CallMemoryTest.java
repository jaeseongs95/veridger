// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.Wire;
import org.veridger.testing.Waits;

@VeridgerKind("UNIT")
class CallMemoryTest {

    private static final long MIB = 1024L * 1024L;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6968")
    @Test
    @DisplayName("the budget is three quarters of the heap in mebibytes; a call takes eight times its length, at least one and at most the budget; the largest call the wire allows fits in a heap of 512 MiB")
    void theShareOfACall() {
        CallMemory memory = new CallMemory(512 * MIB, Duration.ZERO);
        assertThat(memory.total()).isEqualTo(384);
        assertThat(memory.shareOf(0)).isEqualTo(1);
        assertThat(memory.shareOf(1000)).isEqualTo(1);
        assertThat(memory.shareOf(MIB)).isEqualTo(CallMemory.EXPANSION);
        assertThat(memory.shareOf(Wire.MAX_REQUEST_BYTES)).isLessThan(memory.total())
                .isGreaterThanOrEqualTo((int) (Wire.MAX_STDIN_BYTES * (long) CallMemory.EXPANSION / MIB));
        assertThat(new CallMemory(64 * MIB, Duration.ZERO).shareOf(Wire.MAX_REQUEST_BYTES)).as("capped at a small budget").isEqualTo(48);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6969")
    @Test
    @DisplayName("a heap of more mebibytes than an int counts (Runtime.maxMemory without a limit is Long.MAX_VALUE) is a budget of the most shares, never an overflowed count")
    void aHeapBeyondTheCountIsTheLargestBudget() {
        assertThat(new CallMemory(Long.MAX_VALUE, Duration.ZERO).total()).isEqualTo(Integer.MAX_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6970")
    @Test
    @DisplayName("a call waits while others hold the budget and is admitted when they leave; past its wait it is not admitted")
    void callsWaitForTheirShare() throws Exception {
        CallMemory hurried = new CallMemory(4 * MIB, Duration.ofMillis(1));
        assertThat(hurried.enter(hurried.total())).isTrue();
        assertThat(hurried.enter(1)).isFalse();

        CallMemory memory = new CallMemory(4 * MIB, Duration.ofSeconds(30));
        assertThat(memory.enter(memory.total())).isTrue();
        FutureTask<Boolean> waiting = new FutureTask<>(() -> memory.enter(1));
        Thread caller = Thread.ofVirtual().start(waiting);
        Waits.untilOrFail("the call waits for its share", Duration.ofSeconds(10),
                () -> caller.getState() == Thread.State.TIMED_WAITING);
        memory.leave(memory.total());
        assertThat(waiting.get()).isTrue();
    }
}
