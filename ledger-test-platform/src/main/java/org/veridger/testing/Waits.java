// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.time.Duration;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The one way test code lets time pass. A test waits for a condition ({@link #until}), checks that a condition holds for a time
 * ({@link #holdsFor}), or plays a program that keeps the caller waiting ({@link #hang}); it never sleeps a fixed time and hopes
 * that what it waits for has happened by then. A rule of the repository ({@code ledger-arch-checks}) keeps {@code Thread.sleep}
 * out of every test source but this class.
 *
 * <p>The first look comes at once, the next ones after pauses that start at {@value #FIRST_PAUSE_MILLIS} ms and double up to
 * {@value #LONGEST_PAUSE_MILLIS} ms, so a condition that holds early is seen early and one that takes long costs few looks.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Waits {

    /**
     * How long a test waits for what must happen before it takes the run to be stuck. A test that waits for a condition goes on
     * as soon as it holds, so a limit this long costs a passing run nothing, and a slow machine does not fail it.
     */
    public static final Duration STUCK = Duration.ofSeconds(60);

    /** The first pause between two looks, in milliseconds. */
    static final long FIRST_PAUSE_MILLIS = 5;
    /** The longest pause between two looks, in milliseconds. */
    static final long LONGEST_PAUSE_MILLIS = 100;

    /** A condition that a wait looks at; it may throw what the test may throw. */
    @FunctionalInterface
    public interface Condition<E extends Exception> {

        /** Whether the condition holds now. */
        boolean holds() throws E;
    }

    /** The looks of one wait: the pauses between them, until its time is up. */
    private static final class Looks {

        private final long end;
        private long pause = FIRST_PAUSE_MILLIS;

        Looks(Duration time) {
            end = System.nanoTime() + time.toNanos();
        }

        /** Pauses until the next look is due; false, without a pause, once the time is up. */
        boolean another() throws InterruptedException {
            long left = end - System.nanoTime();
            if (left <= 0) {
                return false;
            }
            Thread.sleep(Math.clamp(left / 1_000_000, 1, pause));
            pause = Math.min(pause * 2, LONGEST_PAUSE_MILLIS);
            return true;
        }
    }

    /**
     * Looks at the condition until it holds or {@code timeout} has passed.
     *
     * @return whether the condition held before the time was up (it is looked at once more at the end)
     */
    public static <E extends Exception> boolean until(Duration timeout, Condition<E> condition) throws E, InterruptedException {
        Looks looks = new Looks(timeout);
        do {
            if (condition.holds()) {
                return true;
            }
        } while (looks.another());
        return false;
    }

    /**
     * Like {@link #until}, and fails the test with an {@link AssertionError} that names {@code what} when the condition did not hold
     * in time.
     */
    public static <E extends Exception> void untilOrFail(String what, Duration timeout, Condition<E> condition)
            throws E, InterruptedException {
        if (!until(timeout, condition)) {
            throw new AssertionError("not within " + timeout.toMillis() + " ms: " + what);
        }
    }

    /**
     * Looks at the condition during the whole of {@code duration} (at its start, between, and at its end).
     *
     * @return whether it held at every look; false at the first look at which it did not
     */
    public static <E extends Exception> boolean holdsFor(Duration duration, Condition<E> condition) throws E, InterruptedException {
        Looks looks = new Looks(duration);
        do {
            if (!condition.holds()) {
                return false;
            }
        } while (looks.another());
        return true;
    }

    /**
     * Keeps the calling thread for {@code duration}, as a program that the test plays does when it is slow, does not answer, or
     * runs until it is stopped: a stub of a child process, a stand-in server. The test waits on the subject, not on this.
     */
    public static void hang(Duration duration) throws InterruptedException {
        Thread.sleep(duration);
    }
}
