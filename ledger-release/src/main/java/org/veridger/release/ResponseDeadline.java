// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The one point in time by which a whole HTTP exchange must have ended, its headers and its body. The request timeout of the
 * HTTP client covers the arrival of the headers only, so a server that sends its body slowly would hold the reader for as long
 * as it likes: {@link #remaining()} is the timeout of the next request, and {@link #guard(InputStream)} closes the body, and with
 * it the connection, when the time is up, which ends a read that is waiting.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ResponseDeadline {

    /** The longest time that is counted; a longer one would overflow the arithmetic of {@link System#nanoTime()}. */
    private static final Duration LONGEST = Duration.ofDays(365);

    private final long startedAt = System.nanoTime();
    private final long allowedNanos;

    /** The deadline that ends {@code timeout} from now. */
    public static ResponseDeadline after(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        return new ResponseDeadline((timeout.compareTo(LONGEST) > 0 ? LONGEST : timeout).toNanos());
    }

    /**
     * The time that is left, always positive, for the timeout of a request.
     *
     * @throws HttpTimeoutException when none is left
     */
    public Duration remaining() throws HttpTimeoutException {
        long left = remainingNanos();
        if (left <= 0) {
            throw timedOut(null);
        }
        return Duration.ofNanos(left);
    }

    /**
     * The body of an answer whose reads fail with {@link HttpTimeoutException} once the time is up, also a read that is
     * waiting at that moment. Closing the returned stream closes the body and ends the watch.
     */
    public InputStream guard(InputStream body) {
        return new GuardedBody(Objects.requireNonNull(body, "body"));
    }

    private long remainingNanos() {
        return allowedNanos - (System.nanoTime() - startedAt);
    }

    private static HttpTimeoutException timedOut(@Nullable IOException cause) {
        HttpTimeoutException timeout = new HttpTimeoutException("the response did not end in time");
        if (cause != null) {
            timeout.initCause(cause);
        }
        return timeout;
    }

    /** A step that takes bytes from the body and answers how many. */
    @FunctionalInterface
    private interface Taking {
        long take() throws IOException;
    }

    private final class GuardedBody extends FilterInputStream {

        private final CountDownLatch finished = new CountDownLatch(1);
        private volatile @Nullable IOException abortFailure;

        GuardedBody(InputStream body) {
            super(body);
            Thread.ofPlatform().daemon().name("response-deadline").start(this::abortWhenTimeIsUp);
        }

        private void abortWhenTimeIsUp() {
            try {
                if (!finished.await(remainingNanos(), TimeUnit.NANOSECONDS)) {
                    in.close();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException closeFailure) {
                abortFailure = closeFailure;
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return (int) inTime(() -> in.read(buffer, offset, length));
        }

        @Override
        public long skip(long count) throws IOException {
            return inTime(() -> in.skip(count));
        }

        /** What {@code taking} took from the body, or the timeout when the time was up before it was done. */
        private long inTime(Taking taking) throws IOException {
            long count;
            try {
                count = taking.take();
            } catch (IOException failure) {
                if (remainingNanos() <= 0) {
                    throw withAbortFailure(timedOut(failure));
                }
                throw failure;
            }
            if (remainingNanos() <= 0) {
                throw withAbortFailure(timedOut(null));
            }
            return count;
        }

        private HttpTimeoutException withAbortFailure(HttpTimeoutException timeout) {
            IOException failure = abortFailure;
            if (failure != null) {
                timeout.addSuppressed(failure);
            }
            return timeout;
        }

        @Override
        public void close() throws IOException {
            finished.countDown();
            in.close();
        }
    }
}
