// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.FailureException;
import org.veridger.migrate1x.host.ServiceControl.Result;
import org.veridger.migrate1x.tool.MigrationError;
import org.veridger.testing.Waits;
import java.time.Duration;

/**
 * Unit tests for {@link SystemServiceControl} exercising process execution, combined output capture,
 * non-zero exit codes, missing executable failures, and interrupted wait handling.
 */
class SystemServiceControlTest {

    /** Short-lived child entry point so the interrupted wait test always observes a running process. */
    public static final class BriefHold {
        static void main() throws InterruptedException {
            Waits.hang(Duration.ofMillis(500));
        }
    }

    /** Emits more than 128 KiB across stdout and stderr to exceed OS pipe buffer sizes. */
    public static final class LargeOutputEmitter {
        static void main() {
            String line = "x".repeat(1024);
            for (int i = 0; i < 80; i++) {
                System.out.println(line);
                System.err.println(line);
            }
            System.out.flush();
            System.err.flush();
        }
    }

    private static String currentJavaExecutable() {
        return ProcessHandle.current().info().command().orElseThrow();
    }

    @Test
    @DisplayName("runs executable, captures output, and returns zero or non-zero exit codes")
    void runsExecutableAndCapturesExitCodeAndOutput() {
        SystemServiceControl control = new SystemServiceControl();
        String javaExe = currentJavaExecutable();

        Result ok = control.run(List.of(javaExe, "-version"));
        assertThat(ok.exitCode()).isZero();
        assertThat(ok.output()).isNotBlank();

        Result badFlag = control.run(List.of(javaExe, "--non-existent-flag-for-veridger-test"));
        assertThat(badFlag.exitCode()).isNotZero();
        assertThat(badFlag.output()).isNotBlank();
    }

    @Test
    @DisplayName("reports service command failed when executable cannot be started")
    void reportsFailureWhenExecutableIsMissing(@TempDir Path dir) {
        SystemServiceControl control = new SystemServiceControl();
        String missing = dir.resolve("missing-service-control-binary").toString();

        assertThatThrownBy(() -> control.run(List.of(missing, "status")))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                    assertThat(e.getCause()).isInstanceOf(IOException.class);
                    assertThat(e.arguments()).contains(missing + " status");
                });
    }

    @Test
    @DisplayName("restores interrupt flag and reports interrupted when wait is interrupted")
    void restoresInterruptFlagWhenInterrupted() {
        SystemServiceControl control = new SystemServiceControl();
        String javaExe = currentJavaExecutable();
        String classpath = System.getProperty("java.class.path");

        Thread.currentThread().interrupt();
        boolean restored;
        try {
            assertThatThrownBy(() -> control.run(List.of(javaExe, "-cp", classpath, BriefHold.class.getName())))
                    .isInstanceOfSatisfying(FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                        assertThat(e.getCause()).isInstanceOf(InterruptedException.class);
                        assertThat(e.arguments()).contains("interrupted");
                    });
        } finally {
            // read and cleared in one step, so the flag never reaches the next test of this thread
            restored = Thread.interrupted();
        }
        assertThat(restored).as("the interrupt flag is restored").isTrue();
    }

    @Test
    @DisplayName("drains large combined stdout and stderr concurrently without pipe deadlock and caps retained output")
    void drainsLargeOutputConcurrentlyWithoutDeadlock() {
        SystemServiceControl control = new SystemServiceControl();
        String javaExe = currentJavaExecutable();
        String classpath = System.getProperty("java.class.path");

        Result result = control.run(List.of(javaExe, "-cp", classpath, LargeOutputEmitter.class.getName()));

        assertThat(result.exitCode()).isZero();
        assertThat(result.output().getBytes(StandardCharsets.UTF_8).length)
                .isEqualTo(SystemServiceControl.MAX_OUTPUT);
    }

    @Test
    @DisplayName("forcibly terminates timed-out processes and reports timeout, preserving interrupt flag if drainer join is interrupted")
    void reportsTimeoutAndHandlesInterruptedDrainerJoin() {
        SystemServiceControl control = new SystemServiceControl();

        // 1. Clean timeout: waitFor returns false -> destroyForcibly called and timeout FailureException thrown
        AtomicBoolean destroyed = new AtomicBoolean();
        Process timedOut = new StubProcess(new ByteArrayInputStream("partial".getBytes(StandardCharsets.UTF_8)),
                false, false, destroyed);
        assertThatThrownBy(() -> control.execute(() -> timedOut, "systemctl stop veridger"))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                    assertThat(e.arguments()).containsExactly("systemctl stop veridger", "timeout");
                });
        assertThat(destroyed).isTrue();

        // 2. Timeout where caller thread is interrupted before joinQuietly -> restores interrupt flag and reports timeout
        CountDownLatch releaseDrainer = new CountDownLatch(1);
        AtomicBoolean destroyedInterrupted = new AtomicBoolean();
        Process blockingTimedOut = new StubProcess(blockingStream(releaseDrainer), false, true, destroyedInterrupted);
        boolean restored;
        try {
            assertThatThrownBy(() -> control.execute(() -> blockingTimedOut, "systemctl stop veridger"))
                    .isInstanceOfSatisfying(FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                        assertThat(e.arguments()).containsExactly("systemctl stop veridger", "timeout");
                    });
            assertThat(destroyedInterrupted).isTrue();
        } finally {
            restored = Thread.interrupted();
            releaseDrainer.countDown();
        }
        assertThat(restored).as("the interrupt flag is restored").isTrue();
    }

    @Test
    @DisplayName("propagates output stream IOException and handles interrupt while joining output drainer after process exit")
    void propagatesDrainIoExceptionAndHandlesPostExitDrainerInterrupt() {
        SystemServiceControl control = new SystemServiceControl();

        // 1. Failing InputStream during drain -> recorded in readFailure -> wrapped in SERVICE_COMMAND_FAILED
        Process failingReadProcess = failingReadProcess();
        assertThatThrownBy(() -> control.execute(() -> failingReadProcess, "systemctl status veridger"))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                    assertThat(e.getCause()).isInstanceOf(IOException.class);
                    assertThat(e.arguments()).containsExactly("systemctl status veridger", "IOException");
                });

        // 2. Process finishes, then thread is interrupted during drainer.join -> restores interrupt flag and reports interrupted
        CountDownLatch releaseDrainer = new CountDownLatch(1);
        Process interruptedAfterExit = new StubProcess(blockingStream(releaseDrainer), true, true, new AtomicBoolean());
        boolean restored;
        try {
            assertThatThrownBy(() -> control.execute(() -> interruptedAfterExit, "systemctl status veridger"))
                    .isInstanceOfSatisfying(FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                        assertThat(e.getCause()).isInstanceOf(InterruptedException.class);
                        assertThat(e.arguments()).containsExactly("systemctl status veridger", "interrupted");
                    });
        } finally {
            restored = Thread.interrupted();
            releaseDrainer.countDown();
        }
        assertThat(restored).as("the interrupt flag is restored").isTrue();
    }

    /** A process that has exited and whose output fails on every read. */
    private static Process failingReadProcess() {
        InputStream failingStream = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("simulated pipe read failure");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw new IOException("simulated pipe read failure");
            }
        };
        return new StubProcess(failingStream, true, false, new AtomicBoolean());
    }

    private static InputStream blockingStream(CountDownLatch release) {
        return new InputStream() {
            @Override
            public int read() {
                awaitRelease();
                return -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                awaitRelease();
                return -1;
            }

            private void awaitRelease() {
                try {
                    // the test releases it in its finally block, whatever the outcome
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
    }

    private static final class StubProcess extends Process {

        private final InputStream input;
        private final boolean finished;
        private final boolean interruptDuringWait;
        private final AtomicBoolean destroyed;

        StubProcess(InputStream input, boolean finished, boolean interruptDuringWait, AtomicBoolean destroyed) {
            this.input = input;
            this.finished = finished;
            this.interruptDuringWait = interruptDuringWait;
            this.destroyed = destroyed;
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return input;
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            if (interruptDuringWait) {
                Thread.currentThread().interrupt();
            }
            return finished;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
            destroyed.set(true);
        }

        @Override
        public Process destroyForcibly() {
            destroyed.set(true);
            return this;
        }
    }
}
