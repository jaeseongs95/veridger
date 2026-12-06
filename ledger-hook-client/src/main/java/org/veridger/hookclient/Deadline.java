// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.util.function.LongSupplier;

/**
 * The end of a time budget on the monotonic clock of the JVM ({@link System#nanoTime}): a host call has one for the whole of
 * the call, and every wait of the call (the start of a program, the answer, the end of a program that refused the call) is
 * cut to what is left of it. Times are compared by their difference, as {@code System.nanoTime} asks.
 */
final class Deadline {

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private final LongSupplier clock;
    private final long endNanos;
    private final boolean bounded;

    private Deadline(LongSupplier clock, long endNanos, boolean bounded) {
        this.clock = clock;
        this.endNanos = endNanos;
        this.bounded = bounded;
    }

    /** The budget of {@code millis} milliseconds from now. */
    static Deadline after(long millis) {
        return from(System.nanoTime(), millis);
    }

    /** The budget of {@code millis} milliseconds from the moment {@code startNanos} ({@link System#nanoTime}). */
    static Deadline from(long startNanos, long millis) {
        return from(startNanos, millis, System::nanoTime);
    }

    /** {@link #from(long, long)} read off the clock given instead of {@link System#nanoTime} (a fake in the unit tests). */
    static Deadline from(long startNanos, long millis, LongSupplier clock) {
        return new Deadline(clock, startNanos + millis * NANOS_PER_MILLI, true);
    }

    /** No budget: the commands that no host runs ({@code stop}) wait as long as each of their own waits allows. */
    static Deadline none() {
        return new Deadline(System::nanoTime, 0L, false);
    }

    /** The whole milliseconds that are left, at most {@code cap}; 0 or less when the budget is spent. */
    long remainingMillis(long cap) {
        if (!bounded) {
            return cap;
        }
        return Math.min(cap, (endNanos - clock.getAsLong()) / NANOS_PER_MILLI);
    }

    /**
     * A wait of at most {@code cap} milliseconds cut to what is left of the budget: how long it may last ({@link #remainingMillis})
     * and whether the budget, not the cap, set that length. Read once, before the wait: a wait that runs its whole length
     * without what it waits for ran out of time exactly when {@code cutByBudget} is true. Reading the clock again after the
     * wait ({@link #passed}) cannot tell that, as the length is whole milliseconds rounded down and up to one millisecond of
     * the budget can still be left when the wait ends.
     */
    Wait waitUpTo(long cap) {
        long millis = remainingMillis(cap);
        return new Wait(millis, millis < cap);
    }

    /** The length of a wait in milliseconds, and whether the budget cut it below its own cap ({@link #waitUpTo}). */
    record Wait(long millis, boolean cutByBudget) {
    }

    /** Whether the budget is spent. */
    boolean passed() {
        return bounded && endNanos - clock.getAsLong() <= 0;
    }
}
