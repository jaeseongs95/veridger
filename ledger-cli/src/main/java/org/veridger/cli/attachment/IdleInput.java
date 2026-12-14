// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * An input stream that gives up when it delivers nothing for the idle time. The request timeout of the HTTP client only covers
 * the arrival of the answer headers, so a body that stops flowing would block a read for ever; here the read runs on a thread of
 * its own, and when it is idle for too long the stream is closed, which ends the read, and the caller gets a
 * {@link SocketTimeoutException}.
 */
final class IdleInput implements AutoCloseable {

    private final InputStream source;
    private final Duration idle;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();

    IdleInput(InputStream source, Duration idle) {
        this.source = source;
        this.idle = idle;
    }

    /** As {@link InputStream#read(byte[])}; a read that does not end within the idle time closes the stream and fails. */
    int read(byte[] buffer) throws IOException {
        Future<Integer> pending = reader.submit(() -> source.read(buffer));
        try {
            return pending.get(idle.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException stalled) {
            pending.cancel(true);
            source.close();
            SocketTimeoutException timeout = new SocketTimeoutException("no data for " + idle.toSeconds() + " s");
            timeout.initCause(stalled);
            throw timeout;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            source.close();
            throw new IOException("interrupted", interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException(failed.getCause());
        }
    }

    @Override
    public void close() throws IOException {
        reader.shutdownNow();
        source.close();
    }
}
