// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import org.springframework.core.task.SimpleAsyncTaskExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class IdleInputTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6242")
    @Test
    void aStreamThatDeliversIsReadToItsEnd() throws Exception {
        try (IdleInput input = new IdleInput(new ByteArrayInputStream(new byte[] {1, 2, 3}), Duration.ofSeconds(5), new SimpleAsyncTaskExecutor())) {
            byte[] buffer = new byte[8];
            assertThat(input.read(buffer)).isEqualTo(3);
            assertThat(input.read(buffer)).isEqualTo(-1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6243")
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
        try (IdleInput input = new IdleInput(silent, Duration.ofMillis(200), new SimpleAsyncTaskExecutor())) {
            assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(SocketTimeoutException.class);
        }
        assertThat(closed).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6244")
    @Test
    void aFailureOfTheStreamIsPassedOn() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("reset");
            }
        };
        try (IdleInput input = new IdleInput(broken, Duration.ofSeconds(5), new SimpleAsyncTaskExecutor())) {
            assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(IOException.class).hasMessage("reset");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7167")
    @Test
    @DisplayName("an idle time below a millisecond is waited for in full, not cut to no time at all")
    void anIdleTimeBelowAMillisecondIsKept() throws Exception {
        Duration idle = Duration.ofNanos(950_000);
        for (int attempt = 0; attempt < 100; attempt++) {
            try (SilentInput silent = new SilentInput(null); IdleInput input = new IdleInput(silent, idle, new SimpleAsyncTaskExecutor())) {
                long start = System.nanoTime();
                assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(SocketTimeoutException.class);
                assertThat(System.nanoTime() - start).isGreaterThanOrEqualTo(idle.toNanos());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7168")
    @Test
    @DisplayName("a stream that also fails to close is told as idle, and the failure to close it is kept")
    void aFailureToCloseAnIdleStreamIsKept() {
        IOException closeFailure = new IOException("close broke");
        assertThatThrownBy(() -> {
            try (SilentInput stuck = new SilentInput(closeFailure);
                    IdleInput input = new IdleInput(stuck, Duration.ofMillis(50), new SimpleAsyncTaskExecutor())) {
                assertThat(input.read(new byte[4])).isNegative();
            }
        }).isInstanceOfSatisfying(SocketTimeoutException.class,
                idle -> assertThat(idle.getSuppressed()).contains(closeFailure));
    }

    /** Delivers nothing until it is closed, which fails when {@code closeFailure} is given. */
    @RequiredArgsConstructor
    private static final class SilentInput extends InputStream {

        private final CountDownLatch closed = new CountDownLatch(1);
        private final @Nullable IOException closeFailure;

        @Override
        public int read() throws IOException {
            try {
                closed.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("closed", interrupted);
            }
            return -1;
        }

        @Override
        public void close() throws IOException {
            closed.countDown();
            if (closeFailure != null) {
                throw closeFailure;
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6245")
    @Test
    void anUncheckedFailureOfTheStreamBecomesAnIoFailure() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() {
                throw new IllegalStateException("odd");
            }
        };
        try (IdleInput input = new IdleInput(broken, Duration.ofSeconds(5), new SimpleAsyncTaskExecutor())) {
            assertThatThrownBy(() -> input.read(new byte[4])).isInstanceOf(IOException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8056")
    @Test
    @DisplayName("an error of the JVM in the read reaches the caller as it is, never as a failure of the stream")
    void anErrorOfTheJvmIsNoFailureOfTheStream() throws Exception {
        Error fatal = new InternalError("out of something");
        InputStream broken = new InputStream() {
            @Override
            public int read() {
                throw fatal;
            }
        };
        try (IdleInput input = new IdleInput(broken, Duration.ofSeconds(5), new SimpleAsyncTaskExecutor())) {
            assertThatThrownBy(() -> input.read(new byte[4])).isSameAs(fatal);
        }
    }
}
