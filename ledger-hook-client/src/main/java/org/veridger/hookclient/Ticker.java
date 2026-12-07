// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.util.function.LongSupplier;

/**
 * The clock and the pause of the waits of a client: the start of a program, the end of one, the budget of a host call. A client
 * reads the monotonic clock of the JVM and sleeps for real ({@link #SYSTEM}); the unit tests give one whose time moves only when
 * a wait pauses, so that what a wait decides is a function of the times it is given and not of how busy the machine is.
 */
interface Ticker extends LongSupplier {

    /** The monotonic clock of the JVM and {@link Thread#sleep}. */
    Ticker SYSTEM = new Ticker() {
        @Override
        public long nanoTime() {
            return System.nanoTime();
        }

        @Override
        public void sleep(long millis) throws InterruptedException {
            Thread.sleep(millis);
        }
    };

    /** The time on the clock of this ticker, in nanoseconds (compare differences only, as {@link System#nanoTime} asks). */
    long nanoTime();

    /** Pauses for {@code millis} milliseconds. */
    void sleep(long millis) throws InterruptedException;

    /** {@link #nanoTime()}: a ticker is the clock of a {@link Deadline}. */
    @Override
    default long getAsLong() {
        return nanoTime();
    }
}
