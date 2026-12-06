// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

/**
 * The end of a time budget on the monotonic clock of the JVM ({@link System#nanoTime}): a host call has one for the whole of
 * the call, and every wait of the call (the start of a program, the answer, the end of a program that refused the call) is
 * cut to what is left of it. Times are compared by their difference, as {@code System.nanoTime} asks.
 */
final class Deadline {

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private final long endNanos;
    private final boolean bounded;

    private Deadline(long endNanos, boolean bounded) {
        this.endNanos = endNanos;
        this.bounded = bounded;
    }

    /** The budget of {@code millis} milliseconds from now. */
    static Deadline after(long millis) {
        return from(System.nanoTime(), millis);
    }

    /** The budget of {@code millis} milliseconds from the moment {@code startNanos} ({@link System#nanoTime}). */
    static Deadline from(long startNanos, long millis) {
        return new Deadline(startNanos + millis * NANOS_PER_MILLI, true);
    }

    /** No budget: the commands that no host runs ({@code stop}) wait as long as each of their own waits allows. */
    static Deadline none() {
        return new Deadline(0L, false);
    }

    /** The whole milliseconds that are left, at most {@code cap}; 0 or less when the budget is spent. */
    long remainingMillis(long cap) {
        if (!bounded) {
            return cap;
        }
        return Math.min(cap, (endNanos - System.nanoTime()) / NANOS_PER_MILLI);
    }

    /** Whether the budget is spent. */
    boolean passed() {
        return bounded && endNanos - System.nanoTime() <= 0;
    }
}
