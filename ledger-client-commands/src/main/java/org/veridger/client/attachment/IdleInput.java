// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.task.AsyncTaskExecutor;

/**
 * An input stream that gives up when it delivers nothing for the idle time. The request timeout of the HTTP client only covers
 * the arrival of the answer headers, so a body that stops flowing would block a read forever; here the read runs on a thread of
 * its own, and when it is idle for too long the stream is closed, which ends the read, and the caller gets a
 * {@link SocketTimeoutException}.
 */
@RequiredArgsConstructor
final class IdleInput implements AutoCloseable {

    private final InputStream source;
    private final Duration idle;
    /** Runs each read on a thread other than the caller's; the program owns it, so this stream does not end it. */
    private final AsyncTaskExecutor reader;
    /** The read in flight, cancelled when the stream is closed under it. */
    private @Nullable Future<Integer> pending;

    /** As {@link InputStream#read(byte[])}; a read that does not end within the idle time closes the stream and fails. */
    int read(byte[] buffer) throws IOException {
        Future<Integer> submitted = reader.submit(() -> source.read(buffer));
        pending = submitted;
        try {
            return submitted.get(idle.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException stalled) {
            submitted.cancel(true);
            SocketTimeoutException timeout = new SocketTimeoutException("no data for " + idle);
            timeout.initCause(stalled);
            throw closedAfter(timeout);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw closedAfter(new IOException("interrupted", interrupted));
        } catch (ExecutionException failed) {
            switch (failed.getCause()) {
                case IOException io -> throw io;
                // an error of the JVM is no failure of the stream
                case Error fatal -> throw fatal;
                default -> throw new IOException(failed.getCause());
            }
        }
    }

    /** Closes the stream, which ends the read that is waiting, and gives {@code failure} back with a failure to close it. */
    private IOException closedAfter(IOException failure) {
        try {
            source.close();
        } catch (IOException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
        return failure;
    }

    @Override
    public void close() throws IOException {
        if (pending != null) {
            pending.cancel(true);
        }
        source.close();
    }
}
