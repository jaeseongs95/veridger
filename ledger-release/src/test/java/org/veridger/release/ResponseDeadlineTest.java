// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class ResponseDeadlineTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7129")
    @Test
    @DisplayName("bytes that are skipped count as read: before the deadline they are left out, after it the skip is a timeout")
    void skipHoldsTheDeadline() throws IOException {
        try (InputStream body = ResponseDeadline.after(Duration.ofDays(1)).guard(new ByteArrayInputStream(new byte[] {1, 2, 3}))) {
            assertThat(body.skip(2)).isEqualTo(2);
            assertThat(body.read()).isEqualTo(3);
        }

        ResponseDeadline over = ResponseDeadline.after(Duration.ofNanos(1));
        long now = System.nanoTime();
        while (System.nanoTime() == now) {
            Thread.onSpinWait();
        }
        try (InputStream body = over.guard(new ByteArrayInputStream(new byte[] {1, 2, 3}))) {
            assertThatThrownBy(() -> body.skip(2)).isInstanceOf(HttpTimeoutException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7130")
    @Test
    @DisplayName("a skip that waits when the deadline comes is ended as a timeout, with the failure of the closed body as its cause")
    void aWaitingSkipIsEnded() throws IOException {
        IOException closed = new IOException("stream closed");
        CountDownLatch closing = new CountDownLatch(1);
        InputStream waiting = new InputStream() {
            @Override
            public int read() throws IOException {
                throw closed;
            }

            @Override
            public long skip(long count) throws IOException {
                try {
                    closing.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw closed;
            }

            @Override
            public void close() {
                closing.countDown();
            }
        };

        try (InputStream body = ResponseDeadline.after(Duration.ofMillis(50)).guard(waiting)) {
            assertThatThrownBy(() -> body.skip(2)).isInstanceOf(HttpTimeoutException.class).hasCause(closed);
        }
    }
}
