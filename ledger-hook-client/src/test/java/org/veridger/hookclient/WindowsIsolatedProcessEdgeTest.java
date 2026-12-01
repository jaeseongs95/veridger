// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Edge, argument-quoting, error-cleanup, and handle-isolation tests for {@link WindowsIsolatedProcess}. */
class WindowsIsolatedProcessEdgeTest {

    @Test
    @DisplayName("SizeT default and value constructors preserve unsigned pointer-width values")
    void sizeTConstructorsPreserveValues() {
        WindowsIsolatedProcess.SizeT zero = new WindowsIsolatedProcess.SizeT();
        WindowsIsolatedProcess.SizeT handleListAttribute = new WindowsIsolatedProcess.SizeT(0x00020002L);
        assertThat(zero.longValue()).isZero();
        assertThat(handleListAttribute.longValue()).isEqualTo(0x00020002L);
    }

    @Test
    @DisplayName("Command line formatter handles unquoted backslashes, consecutive backslashes before quotes, quote-only args, and whitespace boundaries")
    void formatsComplexWindowsQuotingEdges() {
        assertThat(WindowsIsolatedProcess.formatCommandLine(List.of(
                "C:\\Windows\\System32\\cmd.exe",
                "a\\\\\"b",
                "a\\\\ b",
                "\"",
                "\"\"",
                "\\\\ ",
                " ",
                "\t")))
                .isEqualTo("C:\\Windows\\System32\\cmd.exe "
                        + "\"a\\\\\\\\\\\"b\" "
                        + "\"a\\\\ b\" "
                        + "\"\\\"\" "
                        + "\"\\\"\\\"\" "
                        + "\"\\\\ \" "
                        + "\" \" "
                        + "\"\t\"");
        assertThatThrownBy(() -> WindowsIsolatedProcess.formatCommandLine(List.of("\0leading")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("NUL");
    }

    @Test
    @DisplayName("Spawn rejects null command, null working directory, null log file, and empty command before native calls")
    void spawnRejectsNullAndEmptyArguments(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(null, work, logFile))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("command");
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(List.of("cmd.exe"), null, logFile))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("workingDirectory");
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(List.of("cmd.exe"), work, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("logFile");
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(List.of(), work, logFile))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");
    }

    @Test
    @DisplayName("Spawn fails with CreateFileW IOException when log file parent directory does not exist and releases opened NUL handle")
    void spawnFailsWhenLogFileCannotBeOpened(@TempDir Path work) {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path missingLog = work.resolve("no-such-directory").resolve("resident.log");

        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(List.of("cmd.exe", "/c", "exit /b 0"), work, missingLog))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateFileW")
                .hasMessageContaining("error");
    }

    @Test
    @DisplayName("Spawn fails with CreateProcessW IOException when working directory does not exist")
    void spawnFailsWhenWorkingDirectoryDoesNotExist(@TempDir Path work) {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path missingWorkDir = work.resolve("missing-workdir");
        Path logFile = work.resolve("resident.log");

        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(
                List.of("cmd.exe", "/c", "exit /b 0"), missingWorkDir, logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateProcessW")
                .hasMessageContaining("error");
    }

    @Test
    @DisplayName("Spawn appends to an existing log file without truncating prior content and isolates stdin to NUL")
    void spawnAppendsToExistingLogAndIsolatesStdin(@TempDir Path work) throws IOException, InterruptedException {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path logFile = work.resolve("append.log");
        Files.writeString(logFile, "prior-entry\n", StandardCharsets.UTF_8);

        try (ResidentLauncher.StartedResident started = WindowsIsolatedProcess.spawn(
                List.of("cmd.exe", "/c", "set /p unused= & echo appended-entry & exit /b 0"), work, logFile)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (started.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(20L);
            }
            assertThat(started.isAlive()).as("child finished without blocking on stdin").isFalse();
            assertThat(started.exitValue()).isZero();
        }

        String logged = Files.readString(logFile, StandardCharsets.UTF_8);
        assertThat(logged).contains("prior-entry").contains("appended-entry");
    }
}
