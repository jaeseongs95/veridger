// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.io.Serial;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.FileLock;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * Waits for the exclusive lock of a lock file, without polling: the caller sleeps until the lock is free or the limit is reached.
 *
 * <p>Two holders can compete. Another process: the lock is asked for on an {@link AsynchronousFileChannel}, whose request the
 * operating system answers when the lock is free, and which closing the channel cancels on every platform. A blocking
 * {@code FileChannel.lock()} cannot have a limit: on Windows the channel cannot even be closed while a thread is blocked in it.
 * Another thread of this process: the operating system lock belongs to the whole process, so a second lock of the same file in
 * one process would be refused at once ({@link java.nio.channels.OverlappingFileLockException}) instead of waiting; a semaphore of
 * the file, taken first and within the same limit, makes the threads of one process wait their turn.
 *
 * <p>The semaphore of a file is found by the real path of the file, as the operating system lock is: two names of one file (a
 * folder reached through a junction or a link) share one turn. It is kept only while a thread holds or waits for it, so the
 * table does not grow with every lock file that ever was.
 */
public final class FileLocks {

    private static final Map<Path, Turn> IN_PROCESS = new ConcurrentHashMap<>();
    private static final Duration LONGEST = Duration.ofNanos(Long.MAX_VALUE);

    private FileLocks() {
    }

    /** The turn of one file within this process, and how many threads hold or wait for it; changed only inside the map. */
    private static final class Turn {

        private final Semaphore semaphore = new Semaphore(1);
        private int users;
    }

    /** The lock of one file and the channel it was taken on, both held until {@link #close}. */
    public static final class Held implements java.io.Closeable {

        private final AsynchronousFileChannel channel;
        private final FileLock lock;
        private final Path key;
        private final Turn turn;
        private boolean released;

        private Held(AsynchronousFileChannel channel, FileLock lock, Path key, Turn turn) {
            this.channel = channel;
            this.lock = lock;
            this.key = key;
            this.turn = turn;
        }

        /** The lock of the operating system. */
        public FileLock lock() {
            return lock;
        }

        @Override
        public synchronized void close() throws IOException {
            if (released) {
                return;
            }
            released = true;
            try {
                channel.close();
            } finally {
                release(key, turn);
            }
        }
    }

    /**
     * What a lock that is being taken has so far: its use of the turn, the semaphore, the channel. All of it is given back when
     * the lock is not reached, whatever stopped it (an {@code Error} as well as an exception); a failure to close the channel is
     * kept as a suppressed exception of that.
     */
    private static final class Taking implements java.io.Closeable {

        private final Path key;
        private final Turn turn;
        private boolean ours;
        private @Nullable AsynchronousFileChannel channel;
        private boolean held;

        Taking(Path key) {
            this.key = key;
            this.turn = enter(key);
        }

        Held hold(AsynchronousFileChannel locked, FileLock lock) {
            Held result = new Held(locked, lock, key, turn);
            held = true;
            return result;
        }

        @Override
        public void close() throws IOException {
            if (held) {
                return;
            }
            try {
                if (channel != null) {
                    channel.close();
                }
            } finally {
                if (ours) {
                    release(key, turn);
                } else {
                    leave(key);
                }
            }
        }
    }

    /** The limit of a wait ran out while another program or thread kept the lock. */
    public static final class Busy extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        public Busy(Path file, Duration limit) {
            super("the lock " + file + " was held by another program or thread for more than " + millisOf(limit) + " ms");
        }

        private static long millisOf(Duration limit) {
            return limit.compareTo(Duration.ofMillis(Long.MAX_VALUE)) >= 0 ? Long.MAX_VALUE : limit.toMillis();
        }
    }

    /**
     * The exclusive lock of the lock file {@code file}, which must exist (its protection is made by the caller that creates it) and
     * is never a link, once it is free. When {@code limit} passes first it throws {@link Busy}. A limit that is already spent (zero
     * or negative, as a deadline that has passed gives) does not wait; a limit beyond what the clock can count waits as long as it
     * can count.
     */
    public static Held lock(Path file, Duration limit) throws IOException {
        long started = System.nanoTime();
        long limitNanos = nanosOf(limit);
        Path key = realName(file);
        try (Taking taking = new Taking(key)) {
            taking.ours = acquire(taking.turn, key, remaining(started, limitNanos));
            if (!taking.ours) {
                throw new Busy(key, limit);
            }
            AsynchronousFileChannel channel = AsynchronousFileChannel.open(key, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            taking.channel = channel;
            return taking.hold(channel, processLock(key, channel, limit, remaining(started, limitNanos)));
        }
    }

    private static boolean acquire(Turn turn, Path key, long remainingNanos) throws IOException {
        try {
            return turn.semaphore.tryAcquire(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for the lock " + key, interrupted);
        }
    }

    /** The nanoseconds of {@code limit}: none for a spent limit, the most the clock can count for a longer one. */
    private static long nanosOf(Duration limit) {
        if (limit.isNegative()) {
            return 0;
        }
        return limit.compareTo(LONGEST) >= 0 ? Long.MAX_VALUE : limit.toNanos();
    }

    /**
     * The name of {@code file} with the links and junctions of its folders resolved and its own name as the file system spells it,
     * but the file itself not followed: a link there is still refused when the channel is opened.
     */
    private static Path realName(Path file) throws IOException {
        Path absolute = file.toAbsolutePath();
        Path folder = absolute.getParent();
        Path named = folder == null ? absolute : folder.toRealPath().resolve(absolute.getFileName());
        return named.toRealPath(LinkOption.NOFOLLOW_LINKS);
    }

    /** The nanoseconds left of {@code limitNanos} counted from {@code started}, never negative. */
    private static long remaining(long started, long limitNanos) {
        return Math.max(0, limitNanos - (System.nanoTime() - started));
    }

    /** The turn of {@code key}, made when no thread holds or waits for it, counted as used by one more thread. */
    private static Turn enter(Path key) {
        return IN_PROCESS.compute(key, (ignored, known) -> {
            Turn turn = known == null ? new Turn() : known;
            turn.users++;
            return turn;
        });
    }

    /** One thread less uses the turn of {@code key}; the last one takes it out of the table. */
    private static void leave(Path key) {
        IN_PROCESS.computeIfPresent(key, (ignored, turn) -> --turn.users == 0 ? null : turn);
    }

    private static void release(Path key, Turn turn) {
        turn.semaphore.release();
        leave(key);
    }

    /** Whether {@code file}, which must exist, has a turn now: a thread of this process holds or waits for its lock. */
    static boolean hasTurn(Path file) throws IOException {
        return IN_PROCESS.containsKey(realName(file));
    }

    /** Asks the operating system for the lock; a failure leaves the channel open for the caller to close. */
    private static FileLock processLock(Path key, AsynchronousFileChannel channel, Duration limit, long remainingNanos)
            throws IOException {
        Future<FileLock> waiting = channel.lock();
        try {
            return waiting.get(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException outOfTime) {
            throw new Busy(key, limit);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for the lock " + key, interrupted);
        } catch (ExecutionException failed) {
            throw unwrap(failed.getCause(), key, limit);
        }
    }

    private static IOException unwrap(Throwable cause, Path key, Duration limit) {
        return switch (cause) {
            case AsynchronousCloseException _ -> new Busy(key, limit);
            case IOException io -> io;
            case RuntimeException runtime -> throw runtime;
            case Error error -> throw error;
            default -> new IOException(cause);
        };
    }
}
