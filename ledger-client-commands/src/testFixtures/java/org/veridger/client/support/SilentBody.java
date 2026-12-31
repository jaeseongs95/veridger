// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.support;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

/** The body of an answer that has sent its first bytes and then says nothing until its reader closes it. */
public final class SilentBody extends InputStream {

    private final InputStream sent;
    private final CountDownLatch closed = new CountDownLatch(1);

    public SilentBody(String sent) {
        this.sent = new ByteArrayInputStream(sent.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public int read() throws IOException {
        int next = sent.read();
        if (next >= 0) {
            return next;
        }
        try {
            closed.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while the body was silent");
        }
        throw new IOException("closed");
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        int count = sent.read(buffer, offset, length);
        // nothing is left of what was sent: wait like a single read does
        return count >= 0 ? count : read();
    }

    @Override
    public void close() {
        closed.countDown();
    }
}
