// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class WaitsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5967")
    @Test
    @DisplayName("until returns true at the first look at which the condition holds, and looks no more")
    void untilStopsAtTheFirstLookThatHolds() throws Exception {
        AtomicInteger looks = new AtomicInteger();

        assertThat(Waits.until(Duration.ofSeconds(10), () -> looks.incrementAndGet() == 3)).isTrue();

        assertThat(looks).hasValue(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5968")
    @Test
    @DisplayName("until gives up when the time is up and returns false, after it looked at the condition more than once")
    void untilGivesUpAtTheTimeout() throws Exception {
        AtomicInteger looks = new AtomicInteger();
        long start = System.nanoTime();

        assertThat(Waits.until(Duration.ofMillis(60), () -> {
            looks.incrementAndGet();
            return false;
        })).isFalse();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(60));
        assertThat(looks.get()).isGreaterThan(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5969")
    @Test
    @DisplayName("untilOrFail fails with an AssertionError that names what was awaited, and passes when the condition holds")
    void untilOrFailNamesWhatWasAwaited() throws Exception {
        assertThatThrownBy(() -> Waits.untilOrFail("the address file", Duration.ofMillis(20), () -> false))
                .isInstanceOf(AssertionError.class).hasMessageContaining("the address file").hasMessageContaining("20 ms");
        Waits.untilOrFail("a true condition", Duration.ofMillis(20), () -> true);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5970")
    @Test
    @DisplayName("holdsFor looks during the whole time and returns true when the condition held at every look")
    void holdsForLooksDuringTheWholeTime() throws Exception {
        AtomicInteger looks = new AtomicInteger();
        long start = System.nanoTime();

        assertThat(Waits.holdsFor(Duration.ofMillis(60), () -> looks.incrementAndGet() > 0)).isTrue();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(60));
        assertThat(looks.get()).isGreaterThan(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5971")
    @Test
    @DisplayName("holdsFor returns false at the first look at which the condition no longer holds, before the time is up")
    void holdsForStopsAtTheFirstLookThatFails() throws Exception {
        AtomicInteger looks = new AtomicInteger();
        long start = System.nanoTime();

        assertThat(Waits.holdsFor(Duration.ofSeconds(10), () -> looks.incrementAndGet() < 3)).isFalse();

        assertThat(looks).hasValue(3);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5972")
    @Test
    @DisplayName("what the condition throws reaches the test unchanged")
    void theExceptionOfTheConditionReachesTheTest() {
        assertThatThrownBy(() -> Waits.until(Duration.ofSeconds(1), () -> {
            throw new IOException("unreadable");
        })).isInstanceOf(IOException.class).hasMessage("unreadable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5973")
    @Test
    @DisplayName("an interrupted wait ends with InterruptedException")
    void anInterruptedWaitEnds() throws Exception {
        // the interrupts stay on a thread of this test, so none can reach the thread that runs the other tests
        try (ExecutorService waiting = Executors.newSingleThreadExecutor()) {
            Future<?> ended = waiting.submit(() -> {
                Thread.currentThread().interrupt();
                assertThatThrownBy(() -> Waits.until(Duration.ofSeconds(10), () -> false)).isInstanceOf(InterruptedException.class);
                Thread.currentThread().interrupt();
                assertThatThrownBy(() -> Waits.hang(Duration.ofSeconds(10))).isInstanceOf(InterruptedException.class);
            });
            ended.get(30, TimeUnit.SECONDS);
        }
    }
}
