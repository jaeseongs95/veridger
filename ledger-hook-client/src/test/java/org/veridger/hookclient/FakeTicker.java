// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.veridger.files.FileLocks;
import org.veridger.testing.Waits;

/**
 * A clock whose time moves only when a wait pauses ({@link #sleep}), by exactly the length of the pause; it never sleeps for real.
 * What a wait decides (to give up, to look again) is then a function of the times that a test gives, the same on an idle and on a
 * loaded machine. Actions can be set to happen at a time ({@link #at}): a program that gets ready after 1.2 s writes its address
 * file when the clock passes that time.
 */
final class FakeTicker implements Ticker {

    private static final long NANOS_PER_MILLI = 1_000_000L;
    /** How long, in real time, a lock wait looks for a holder on another thread of the test to let go after each step. */
    private static final Duration HOLDER_LOOK = Duration.ofMillis(20);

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
    private volatile Duration holderLook = HOLDER_LOOK;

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

    /**
     * The lock wait on this clock: a holder in this JVM (a test that plays another call) is seen through {@code tryLock}, and the
     * clock moves in steps of {@link ResidentLauncher#POLL_MILLIS} until the holder lets go or {@code millis} have passed, so that
     * a test decides by the times it gives when the holder lets go. The system ticker blocks instead ({@link FileLocks}); a
     * blocked wait leaves the holder its real time, so after each step a holder that runs on a thread of the test gets a short
     * look in real time ({@link #HOLDER_LOOK}) to let go, instead of this wait running through its whole limit on this clock first.
     * A holder that never lets go gets none ({@link #holderNeverLetsGo}).
     */
    @Override
    public Closeable awaitLock(Path file, long millis) throws IOException {
        FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE);
        long waited = 0;
        try {
            while (true) {
                if (tryLock(channel)) {
                    return channel;
                }
                if (waited >= millis) {
                    channel.close();
                    throw new FileLocks.Busy(file, Duration.ofMillis(millis));
                }
                long step = Math.min(ResidentLauncher.POLL_MILLIS, millis - waited);
                sleep(step);
                waited += step;
                // the real wait leaves a holder on another thread of the test its time: a short look in real time
                if (Waits.until(holderLook, () -> tryLock(channel))) {
                    return channel;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            channel.close();
            throw new IOException("interrupted", interrupted);
        }
    }

    private static boolean tryLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock() != null;
        } catch (OverlappingFileLockException heldInThisJvm) {
            return false;
        }
    }

    /** Moves the clock by {@code millis} and runs the actions whose time has come, in the order of their times. */
    void advance(long millis) {
        List<Runnable> due = new ArrayList<>();
        synchronized (this) {
            now += millis * NANOS_PER_MILLI;
            scheduled.sort(Comparator.comparingLong(Scheduled::atNanos));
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

    /**
     * The holder of the lock that is waited for holds it for the whole wait (the test itself holds it), so no step of
     * {@link #awaitLock} gives it real time to let go: each step looks at the lock and goes on.
     */
    void holderNeverLetsGo() {
        holderLook = Duration.ZERO;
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
