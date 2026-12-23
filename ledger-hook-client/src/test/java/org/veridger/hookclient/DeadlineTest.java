// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The budget of a host call ({@link Deadline}). */
@VeridgerKind("UNIT")
class DeadlineTest {

    private static final long HALF_MILLI_NANOS = 500_000L;

    /**
     * A budget of 100 ms whose clock runs with the real one but stops half a millisecond short of its end: right after a
     * wait that was cut to the whole milliseconds left of it, the budget still has 0.5 ms, as it can have at any time on a real
     * clock. Whatever tells "out of time" from another failure by reading the clock again after such a wait sees time left.
     */
    static Deadline stopsHalfAMilliShort() {
        long millis = 100;
        long began = System.nanoTime();
        long endNanos = millis * 1_000_000L;
        LongSupplier clock = () -> Math.min(System.nanoTime() - began + HALF_MILLI_NANOS, endNanos - HALF_MILLI_NANOS);
        return Deadline.from(0L, millis, clock);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2448")
    @Test
    @DisplayName("RHS-08 / WCL-12 a budget has what is left of it, at most the cap of a wait, and is passed when it is spent; no budget gives every wait its cap and never passes (on the clock of the test: 60 s left is 60 000 ms, and a budget of 30 ms is 30 ms past after 60 ms)")
    void aBudgetCutsEveryWait() throws InterruptedException {
        FakeTicker ticker = new FakeTicker();
        Deadline long_ = Deadline.after(60_000, ticker);
        assertThat(long_.remainingMillis(5_000)).as("the cap of the wait is less than what is left").isEqualTo(5_000);
        assertThat(long_.remainingMillis(120_000)).as("what is left is less than the cap").isEqualTo(60_000);
        assertThat(long_.passed()).isFalse();

        Deadline spent = Deadline.after(0, ticker);
        assertThat(spent.remainingMillis(5_000)).isZero();
        assertThat(spent.passed()).isTrue();

        Deadline shortly = Deadline.after(30, ticker);
        ticker.sleep(29);
        assertThat(shortly.passed()).as("1 ms is left").isFalse();
        assertThat(shortly.remainingMillis(5_000)).isEqualTo(1);
        ticker.sleep(31);
        assertThat(shortly.passed()).isTrue();
        assertThat(shortly.remainingMillis(5_000)).isEqualTo(-30);
        assertThat(long_.remainingMillis(120_000)).as("the long budget lost the same 60 ms").isEqualTo(59_940);

        Deadline none = Deadline.none();
        assertThat(none.remainingMillis(5_000)).isEqualTo(5_000);
        assertThat(none.remainingMillis(Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
        assertThat(none.passed()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2447")
    @Test
    @DisplayName("RES-04 a wait within a budget is the whole milliseconds left, at most its cap, and says whether the budget cut it: 149.5 ms left cut a wait of 200 ms to 149 ms by the budget, while 0.5 ms are still left after it; a cap below or equal to what is left is not cut; no budget never cuts")
    void aWaitSaysWhetherTheBudgetCutIt() {
        AtomicLong now = new AtomicLong(HALF_MILLI_NANOS);
        Deadline budget = Deadline.from(0L, 150, now::get);

        Deadline.Wait cut = budget.waitUpTo(200);
        assertThat(cut).isEqualTo(new Deadline.Wait(149, true));
        now.addAndGet(cut.millis() * 1_000_000L);
        assertThat(budget.passed()).as("half a millisecond is left after the whole wait").isFalse();
        assertThat(budget.remainingMillis(200)).isZero();

        now.set(HALF_MILLI_NANOS);
        assertThat(budget.waitUpTo(100)).isEqualTo(new Deadline.Wait(100, false));
        assertThat(budget.waitUpTo(149)).as("a cap equal to what is left").isEqualTo(new Deadline.Wait(149, false));

        now.set(151_000_000L);
        assertThat(budget.passed()).isTrue();
        assertThat(budget.waitUpTo(200).cutByBudget()).isTrue();
        assertThat(budget.waitUpTo(200).millis()).isNegative();

        assertThat(Deadline.none().waitUpTo(5_000)).isEqualTo(new Deadline.Wait(5_000, false));
    }
}
