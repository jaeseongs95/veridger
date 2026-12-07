// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A clock whose time moves only when a wait pauses ({@link #sleep}), by exactly the length of the pause; it never sleeps for real.
 * What a wait decides (to give up, to look again) is then a function of the times that a test gives, the same on an idle and on a
 * loaded machine. Actions can be set to happen at a time ({@link #at}): a program that gets ready after 1.2 s writes its address
 * file when the clock passes that time.
 */
final class FakeTicker implements Ticker {

    private static final long NANOS_PER_MILLI = 1_000_000L;

    /** Called by every pause before the clock moves: a test can hold the pauses of other threads until something happened. */
    interface BeforePause {
        void run() throws InterruptedException;
    }

    private record Scheduled(long atNanos, Runnable action) {
    }

    private final long origin = 7_000_000_000L;
    private final AtomicInteger pauses = new AtomicInteger();
    private final List<Scheduled> scheduled = new ArrayList<>();
    private long now = origin;
    private volatile BeforePause beforePause = () -> { };

    @Override
    public synchronized long nanoTime() {
        return now;
    }

    @Override
    public void sleep(long millis) throws InterruptedException {
        pauses.incrementAndGet();
        beforePause.run();
        advance(millis);
    }

    /** Moves the clock by {@code millis} and runs the actions whose time has come, in the order of their times. */
    void advance(long millis) {
        List<Runnable> due = new ArrayList<>();
        synchronized (this) {
            now += millis * NANOS_PER_MILLI;
            scheduled.sort((a, b) -> Long.compare(a.atNanos(), b.atNanos()));
            while (!scheduled.isEmpty() && scheduled.getFirst().atNanos() - now <= 0) {
                due.add(scheduled.removeFirst().action());
            }
        }
        due.forEach(Runnable::run);
    }

    /** Runs {@code action} once the clock is {@code millis} past its time now. */
    synchronized void at(long millis, Runnable action) {
        scheduled.add(new Scheduled(now + millis * NANOS_PER_MILLI, action));
    }

    void beforePause(BeforePause hook) {
        beforePause = hook;
    }

    /** The milliseconds since the clock was made. */
    synchronized long elapsedMillis() {
        return (now - origin) / NANOS_PER_MILLI;
    }

    /** How many pauses were made. */
    int pauses() {
        return pauses.get();
    }
}
