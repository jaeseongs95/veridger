// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class IdleInputTest {

    @Test
    void aStreamThatDeliversIsReadToItsEnd() throws Exception {
        try (IdleInput input = new IdleInput(new ByteArrayInputStream(new byte[] {1, 2, 3}), Duration.ofSeconds(5))) {
            byte[] buffer = new byte[8];
            assertThat(input.read(buffer)).isEqualTo(3);
            assertThat(input.read(buffer)).isEqualTo(-1);
        }
    }

    @Test
    void aStreamThatStopsIsClosedAndTheReadFailsAfterTheIdleTime() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        AtomicBoolean closed = new AtomicBoolean();
        InputStream silent = new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    blocked.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("closed");
                }
                return -1;
            }

            @Override
            public void close() {
                closed.set(true);
                blocked.countDown();
            }
        };
        try (IdleInput input = new IdleInput(silent, Duration.ofMillis(200))) {
            assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(SocketTimeoutException.class);
        }
        assertThat(closed).isTrue();
    }

    @Test
    void aFailureOfTheStreamIsPassedOn() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("reset");
            }
        };
        try (IdleInput input = new IdleInput(broken, Duration.ofSeconds(5))) {
            assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(IOException.class).hasMessage("reset");
        }
    }

    @Test
    void anUncheckedFailureOfTheStreamBecomesAnIoFailure() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() {
                throw new IllegalStateException("odd");
            }
        };
        try (IdleInput input = new IdleInput(broken, Duration.ofSeconds(5))) {
            assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(IOException.class);
        }
    }
}
