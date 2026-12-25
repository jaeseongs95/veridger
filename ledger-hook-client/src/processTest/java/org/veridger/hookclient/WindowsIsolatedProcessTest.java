// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.Waits;
import java.time.Duration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Unit and live Windows isolated-spawn boundary tests for {@link WindowsIsolatedProcess}. */
@VeridgerKind("CLI")
class WindowsIsolatedProcessTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1455")
    @Test
    @DisplayName("Win32 struct layouts match ABI sizes without loading kernel32")
    void win32StructLayoutsHaveExactAbiSizes() {
        boolean is64Bit = Native.POINTER_SIZE == Long.BYTES;
        Pointer handle = Pointer.createConstant(0x1001L);
        try (var securityAttributes = new WindowsIsolatedProcess.SecurityAttributes();
                var startupInfo = new WindowsIsolatedProcess.StartupInfoEx(handle, handle, handle, handle);
                var processInformation = new WindowsIsolatedProcess.ProcessInformation()) {
            assertThat(securityAttributes.size()).isEqualTo(is64Bit ? 24 : 12);
            assertThat(startupInfo.size()).isEqualTo(is64Bit ? 112 : 72);
            assertThat(processInformation.size()).isEqualTo(is64Bit ? 24 : 16);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1592")
    @Test
    @DisplayName("the startup information holds its length, the flag of the standard handles, the three handles and the attribute list at the offsets of the ABI, and zero everywhere else")
    void startupInformationHoldsItsMembersAtTheOffsetsOfTheAbi() {
        boolean is64Bit = Native.POINTER_SIZE == Long.BYTES;
        long[] expected = new long[is64Bit ? 112 / Integer.BYTES : 72 / Integer.BYTES];
        expected[0] = is64Bit ? 112 : 72;
        expected[(is64Bit ? 60 : 44) / Integer.BYTES] = 0x00000100;
        expected[(is64Bit ? 80 : 56) / Integer.BYTES] = 0x1001;
        expected[(is64Bit ? 88 : 60) / Integer.BYTES] = 0x1002;
        expected[(is64Bit ? 96 : 64) / Integer.BYTES] = 0x1003;
        expected[(is64Bit ? 104 : 68) / Integer.BYTES] = 0x1004;

        try (var startupInfo = new WindowsIsolatedProcess.StartupInfoEx(Pointer.createConstant(0x1001L),
                Pointer.createConstant(0x1002L), Pointer.createConstant(0x1003L), Pointer.createConstant(0x1004L))) {
            long[] written = new long[expected.length];
            for (int i = 0; i < written.length; i++) {
                written[i] = startupInfo.getInt((long) i * Integer.BYTES);
            }
            assertThat(written).containsExactly(expected);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1456")
    @Test
    @DisplayName("Isolated Windows spawn captures stdout and stderr in logFile, reports exact exit codes including 259, and supports idempotent close")
    void spawnsIsolatedProcessCapturesLogsAndReadsExitCode(@TempDir Path work) throws Exception {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path logFile = work.resolve("resident.log");

        ResidentLauncher.StartedResident secondClose;
        // Exit code 259 matches Win32 STILL_ACTIVE: WaitForSingleObject distinguishes running vs exited with 259.
        try (ResidentLauncher.StartedResident started = WindowsIsolatedProcess.spawn(
                List.of("cmd.exe", "/c", "echo out-isolated & echo err-isolated 1>&2 & exit /b 259"), work, logFile)) {
            Waits.until(Duration.ofSeconds(10), () -> !started.isAlive());
            assertThat(started.isAlive()).as("child finished within 10s").isFalse();
            assertThat(started.exitValue()).isEqualTo(259);
            secondClose = started;
        }
        // Second try-with-resources exercises idempotent handle closing without explicit close() lint warnings.
        try (ResidentLauncher.StartedResident duplicate = secondClose) {
            assertThat(duplicate.isAlive()).isFalse();
            assertThatThrownBy(duplicate::exitValue).isInstanceOf(IllegalStateException.class);
        }

        String logged = Files.readString(logFile, StandardCharsets.UTF_8);
        assertThat(logged).contains("out-isolated").contains("err-isolated");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1457")
    @Test
    @DisplayName("Live isolated Windows process reports alive and refuses exitValue until termination")
    void liveIsolatedProcessReportsAliveAndRefusesExitValueWhileRunning(@TempDir Path work) throws Exception {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path logFile = work.resolve("live.log");

        // the child runs until the test makes this file in its working directory
        Path go = work.resolve("go");

        try (ResidentLauncher.StartedResident started = WindowsIsolatedProcess.spawn(
                List.of("powershell.exe", "-NoProfile", "-Command",
                        "while (-not (Test-Path -LiteralPath go)) { Start-Sleep -Milliseconds 20 }; exit 7"),
                work, logFile)) {
            try {
                assertThat(started.isAlive()).as("the child waits for the file").isTrue();
                assertThatThrownBy(started::exitValue).isInstanceOf(IllegalThreadStateException.class);
            } finally {
                Files.createFile(go);
            }
            Waits.untilOrFail("the end of the child", Duration.ofSeconds(60), () -> !started.isAlive());
            assertThat(started.exitValue()).isEqualTo(7);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1458")
    @Test
    @DisplayName("Missing executable surfaces IOException naming CreateProcessW and the Win32 error")
    void missingExecutableSurfacesCreateProcessError(@TempDir Path work) {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path logFile = work.resolve("missing.log");

        assertThatThrownBy(() -> spawnExpectingFailure(
                List.of("nonexistent-binary-ledger-isolated-spawn-test.exe"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateProcessW")
                .hasMessageContaining("error");
    }

    /** Spawns a process where the call must fail; a process it starts after all is closed again. */
    private static void spawnExpectingFailure(List<String> command, Path workingDirectory, Path logFile)
            throws IOException {
        try (var _ = WindowsIsolatedProcess.spawn(command, workingDirectory, logFile)) {
            throw new AssertionError("spawn started a process instead of failing");
        }
    }
}
