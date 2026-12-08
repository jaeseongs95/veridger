// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.FailureException;
import org.veridger.migrate1x.host.ServiceControl.Result;
import org.veridger.migrate1x.tool.MigrationError;

/**
 * Unit tests for {@link SystemServiceControl} exercising process execution, combined output capture,
 * non-zero exit codes, missing executable failures, and interrupted wait handling.
 */
class SystemServiceControlTest {

    /** Short-lived child entry point so the interrupted wait test always observes a running process. */
    public static final class BriefHold {
        public static void main(String[] args) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(500));
        }
    }

    /** Emits more than 128 KiB across stdout and stderr to exceed OS pipe buffer sizes. */
    public static final class LargeOutputEmitter {
        public static void main(String[] args) {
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
        try {
            assertThatThrownBy(() -> control.run(List.of(javaExe, "-cp", classpath, BriefHold.class.getName())))
                    .isInstanceOfSatisfying(FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(MigrationError.SERVICE_COMMAND_FAILED);
                        assertThat(e.getCause()).isInstanceOf(InterruptedException.class);
                        assertThat(e.arguments()).contains("interrupted");
                    });
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("drains large combined stdout and stderr concurrently without pipe deadlock and caps retained output")
    void drainsLargeOutputConcurrentlyWithoutDeadlock() {
        SystemServiceControl control = new SystemServiceControl();
        String javaExe = currentJavaExecutable();
        String classpath = System.getProperty("java.class.path");

        Result result = control.run(List.of(javaExe, "-cp", classpath, LargeOutputEmitter.class.getName()));

        assertThat(result.exitCode()).isZero();
        assertThat(result.output().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isEqualTo(SystemServiceControl.MAX_OUTPUT);
    }
}
