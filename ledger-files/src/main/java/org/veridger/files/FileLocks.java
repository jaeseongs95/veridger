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

/**
 * Waits for the exclusive lock of a lock file, without polling: the caller sleeps until the lock is free or the limit is reached.
 *
 * <p>Two holders can compete. Another process: the lock is asked for on an {@link AsynchronousFileChannel}, whose request the
 * operating system answers when the lock is free, and which closing the channel cancels on every platform. A blocking
 * {@code FileChannel.lock()} cannot have a limit: on Windows the channel cannot even be closed while a thread is blocked in it.
 * Another thread of this process: the operating system lock belongs to the whole process, so a second lock of the same file in
 * one process would be refused at once ({@link java.nio.channels.OverlappingFileLockException}) instead of waiting; a semaphore of
 * the file, taken first and within the same limit, makes the threads of one process wait their turn.
 */
public final class FileLocks {

    private static final Map<Path, Semaphore> IN_PROCESS = new ConcurrentHashMap<>();

    private FileLocks() {
    }

    /** The lock of one file and the channel it was taken on, both held until {@link #close}. */
    public static final class Held implements java.io.Closeable {

        private final AsynchronousFileChannel channel;
        private final FileLock lock;
        private final Semaphore turn;
        private boolean released;

        private Held(AsynchronousFileChannel channel, FileLock lock, Semaphore turn) {
            this.channel = channel;
            this.lock = lock;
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
                turn.release();
            }
        }
    }

    /** The limit of a wait ran out while another program or thread kept the lock. */
    public static final class Busy extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        public Busy(Path file, Duration limit) {
            super("the lock " + file + " was held by another program or thread for more than " + limit.toMillis() + " ms");
        }
    }

    /**
     * The exclusive lock of the lock file {@code file}, which must exist (its protection is made by the caller that creates it) and
     * is never a link, once it is free. When {@code limit} passes first it throws {@link Busy}.
     */
    public static Held lock(Path file, Duration limit) throws IOException {
        Path key = file.toAbsolutePath().normalize();
        long end = System.nanoTime() + limit.toNanos();
        Semaphore turn = IN_PROCESS.computeIfAbsent(key, ignored -> new Semaphore(1));
        boolean ours;
        try {
            ours = turn.tryAcquire(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for the lock " + key, interrupted);
        }
        if (!ours) {
            throw new Busy(key, limit);
        }
        try {
            AsynchronousFileChannel channel = AsynchronousFileChannel.open(key, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            return new Held(channel, processLock(key, channel, limit, Math.max(0, end - System.nanoTime())), turn);
        } catch (IOException | RuntimeException failure) {
            turn.release();
            throw failure;
        }
    }

    private static FileLock processLock(Path key, AsynchronousFileChannel channel, Duration limit, long remainingNanos)
            throws IOException {
        Future<FileLock> waiting = channel.lock();
        try {
            return waiting.get(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException outOfTime) {
            throw closing(channel, new Busy(key, limit));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw closing(channel, new IOException("interrupted while waiting for the lock " + key, interrupted));
        } catch (ExecutionException failed) {
            throw closing(channel, unwrap(failed.getCause(), key, limit));
        }
    }

    private static IOException unwrap(Throwable cause, Path key, Duration limit) {
        if (cause instanceof AsynchronousCloseException) {
            return new Busy(key, limit);
        }
        if (cause instanceof IOException io) {
            return io;
        }
        if (cause instanceof RuntimeException runtime) {
            throw runtime;
        }
        return new IOException(cause);
    }

    /** Closes the channel, which cancels a pending request, keeping a failure to close with the reason the lock was not had. */
    private static IOException closing(AsynchronousFileChannel channel, IOException reason) {
        try {
            channel.close();
        } catch (IOException closeFailure) {
            reason.addSuppressed(closeFailure);
        }
        return reason;
    }
}
