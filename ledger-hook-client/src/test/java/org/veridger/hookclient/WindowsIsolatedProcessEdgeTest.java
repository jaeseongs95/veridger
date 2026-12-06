// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Edge, argument-quoting, Win32 failure-path, error-cleanup, and handle-isolation tests for {@link WindowsIsolatedProcess}. */
class WindowsIsolatedProcessEdgeTest {

    private static final int ERROR_INSUFFICIENT_BUFFER = 122;
    private static final int WAIT_OBJECT_0 = 0x00000000;
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final int WAIT_FAILED = 0xFFFFFFFF;
    private static final int STARTF_USESTDHANDLES = 0x00000100;

    private static final long NUL_HANDLE_ID = 0x1001L;
    private static final long LOG_HANDLE_ID = 0x1002L;
    private static final long PROCESS_HANDLE_ID = 0x1003L;
    private static final long THREAD_HANDLE_ID = 0x1004L;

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
    @DisplayName("Spawn rejects null kernel, null command, null working directory, null log file, and empty command before native calls")
    void spawnRejectsNullAndEmptyArguments(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn((WindowsIsolatedProcess.Kernel32) null,
                List.of("cmd.exe"), work, logFile))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("kernel");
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
    @DisplayName("Fake kernel CreateFileW failures cover null, zero, and negative-one invalid handle boundaries and release opened NUL handle")
    void fakeKernelCreateFileFailuresAndInvalidHandleBoundaries(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");

        for (Pointer invalid : new Pointer[] {null, Pointer.createConstant(0L), Pointer.createConstant(-1L)}) {
            FakeKernel32 nulFail = new FakeKernel32();
            nulFail.nulHandle = invalid;
            nulFail.nulError = 5;
            assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(nulFail, List.of("java", "-version"), work, logFile))
                    .isInstanceOf(IOException.class)
                    .hasMessage("CreateFileW(NUL) failed with error 5");
            assertThat(nulFail.closedHandles).isEmpty();
            assertThat(nulFail.deleteAttrCalls).isZero();
        }

        FakeKernel32 logFail = new FakeKernel32();
        logFail.logHandle = Pointer.createConstant(-1L);
        logFail.logError = 3;
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(logFail, List.of("java", "-version"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateFileW(")
                .hasMessageContaining("failed with error 3");
        assertThat(logFail.closedHandles).containsExactly(NUL_HANDLE_ID);
        assertThat(logFail.deleteAttrCalls).isZero();
    }

    @Test
    @DisplayName("Fake kernel attribute-list and CreateProcessW failures report Win32 errors and release all acquired resources")
    void fakeKernelAttributeListAndCreateProcessFailuresCleanUpResources(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");

        // 1st InitializeProcThreadAttributeList fails with an error other than ERROR_INSUFFICIENT_BUFFER
        FakeKernel32 sizeQueryErr = new FakeKernel32();
        sizeQueryErr.sizeQueryResult = 0;
        sizeQueryErr.sizeQueryError = 87;
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(sizeQueryErr, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("InitializeProcThreadAttributeList failed with error 87");
        assertThat(sizeQueryErr.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
        assertThat(sizeQueryErr.deleteAttrCalls).isZero();

        // 1st InitializeProcThreadAttributeList returns invalid non-positive size
        FakeKernel32 zeroSize = new FakeKernel32();
        zeroSize.attrListBytes = 0L;
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(zeroSize, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("InitializeProcThreadAttributeList returned invalid size 0");
        assertThat(zeroSize.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);

        // 1st call returns non-zero (success), 2nd InitializeProcThreadAttributeList fails
        FakeKernel32 secondInitFail = new FakeKernel32();
        secondInitFail.sizeQueryResult = 1;
        secondInitFail.initAttrListResult = 0;
        secondInitFail.initAttrListError = 8;
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(secondInitFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("InitializeProcThreadAttributeList failed with error 8");
        assertThat(secondInitFail.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
        assertThat(secondInitFail.deleteAttrCalls).isZero();

        // UpdateProcThreadAttribute fails -> deletes attribute list and closes handles
        FakeKernel32 updateFail = new FakeKernel32();
        updateFail.updateAttrResult = 0;
        updateFail.updateAttrError = 87;
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(updateFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("UpdateProcThreadAttribute failed with error 87");
        assertThat(updateFail.deleteAttrCalls).isEqualTo(1);
        assertThat(updateFail.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);

        // CreateProcessW fails -> deletes attribute list and closes handles
        FakeKernel32 createFail = new FakeKernel32();
        createFail.createProcessResult = 0;
        createFail.createProcessError = 2;
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(createFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CreateProcessW failed with error 2");
        assertThat(createFail.deleteAttrCalls).isEqualTo(1);
        assertThat(createFail.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
    }

    @Test
    @DisplayName("Fake kernel post-CreateProcessW and SpawnResources cleanup errors close process handle best-effort and record suppressed failures")
    void fakeKernelPostCreateProcessCleanupAndResourceReleaseErrors(@TempDir Path work) throws IOException {
        Path logFile = work.resolve("resident.log");

        // Closing thread handle fails with IOException -> closes process handle cleanly
        FakeKernel32 threadCloseFail = new FakeKernel32();
        threadCloseFail.failCloseHandles.add(THREAD_HANDLE_ID);
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(threadCloseFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CloseHandle failed with error 6")
                .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
        assertThat(threadCloseFail.closedHandles)
                .containsExactly(THREAD_HANDLE_ID, LOG_HANDLE_ID, NUL_HANDLE_ID, PROCESS_HANDLE_ID);

        // Closing thread handle fails AND best-effort close of process handle also fails -> suppressed recorded
        FakeKernel32 bothCloseFail = new FakeKernel32();
        bothCloseFail.failCloseHandles.add(THREAD_HANDLE_ID);
        bothCloseFail.failCloseHandles.add(PROCESS_HANDLE_ID);
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(bothCloseFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CloseHandle failed with error 6")
                .satisfies(failure -> assertThat(failure.getSuppressed())
                        .hasSize(1)
                        .allSatisfy(suppressed -> assertThat(suppressed)
                                .isInstanceOf(IOException.class)
                                .hasMessage("CloseHandle failed with error 6")));

        // RuntimeException during post-CreateProcessW thread close triggers best-effort process handle cleanup
        FakeKernel32 runtimeThreadFail = new FakeKernel32();
        runtimeThreadFail.throwOnCloseHandles.add(THREAD_HANDLE_ID);
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(runtimeThreadFail, List.of("java"), work, logFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("close boom");
        assertThat(runtimeThreadFail.closedHandles).contains(PROCESS_HANDLE_ID);

        // SpawnResources.close() throws IOException when closing log handle fails
        FakeKernel32 logCloseFail = new FakeKernel32();
        logCloseFail.failCloseHandles.add(LOG_HANDLE_ID);
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(logCloseFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CloseHandle failed with error 6");
        assertThat(logCloseFail.closedHandles)
                .containsExactly(THREAD_HANDLE_ID, LOG_HANDLE_ID, NUL_HANDLE_ID, PROCESS_HANDLE_ID);

        // SpawnResources.close() records RuntimeException from DeleteProcThreadAttributeList plus suppressed close failures
        FakeKernel32 multiReleaseFail = new FakeKernel32();
        multiReleaseFail.deleteAttrException = new IllegalStateException("delete attr boom");
        multiReleaseFail.failCloseHandles.add(LOG_HANDLE_ID);
        multiReleaseFail.failCloseHandles.add(NUL_HANDLE_ID);
        assertThatThrownBy(() -> WindowsIsolatedProcess.spawn(multiReleaseFail, List.of("java"), work, logFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("delete attr boom")
                .satisfies(failure -> assertThat(failure.getSuppressed()).hasSize(2));
        assertThat(multiReleaseFail.closedHandles).contains(PROCESS_HANDLE_ID);

        // Null thread handle skips CloseHandle(hThread) cleanly
        FakeKernel32 nullThreadHandle = new FakeKernel32();
        nullThreadHandle.threadHandle = Pointer.NULL;
        try (WindowsIsolatedProcess.StartedProcess started = WindowsIsolatedProcess.spawn(
                nullThreadHandle, List.of("java"), work, logFile)) {
            assertThat(nullThreadHandle.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
            assertThat(started.isAlive()).isTrue();
        }
        assertThat(nullThreadHandle.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID, PROCESS_HANDLE_ID);
    }

    @Test
    @DisplayName("Fake kernel StartedProcess covers liveness, exit codes including 259, WaitForSingleObject and GetExitCodeProcess errors, and idempotent or failing close")
    void fakeKernelStartedProcessLifecycleAndErrorBranches(@TempDir Path work) throws IOException {
        Path logFile = work.resolve("resident.log");
        FakeKernel32 kernel = new FakeKernel32();

        WindowsIsolatedProcess.StartedProcess started = WindowsIsolatedProcess.spawn(
                kernel, List.of("java", "-jar", "resident app.jar"), work, logFile);

        assertThat(kernel.capturedCommandLine).isEqualTo("java -jar \"resident app.jar\"");
        assertThat(kernel.capturedWorkDir).isEqualTo(work.toAbsolutePath().normalize().toString());
        assertThat(kernel.capturedStartupInfo.startupInfo.dwFlags).isEqualTo(STARTF_USESTDHANDLES);
        assertThat(Pointer.nativeValue(kernel.capturedStartupInfo.startupInfo.hStdInput)).isEqualTo(NUL_HANDLE_ID);
        assertThat(Pointer.nativeValue(kernel.capturedStartupInfo.startupInfo.hStdOutput)).isEqualTo(LOG_HANDLE_ID);
        assertThat(Pointer.nativeValue(kernel.capturedStartupInfo.startupInfo.hStdError)).isEqualTo(LOG_HANDLE_ID);
        assertThat(kernel.capturedStartupInfo.lpAttributeList).isNotNull();
        assertThat(kernel.closedHandles).containsExactly(THREAD_HANDLE_ID, LOG_HANDLE_ID, NUL_HANDLE_ID);

        // Running (WAIT_TIMEOUT)
        kernel.waitResult = WAIT_TIMEOUT;
        assertThat(started.isAlive()).isTrue();
        assertThatThrownBy(started::exitValue)
                .isInstanceOf(IllegalThreadStateException.class)
                .hasMessage("process has not exited");

        // WaitForSingleObject failure (WAIT_FAILED) in both isAlive() and exitValue()
        kernel.waitResult = WAIT_FAILED;
        kernel.waitError = 6;
        assertThatThrownBy(started::isAlive)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("WaitForSingleObject failed with status -1, error 6");
        assertThatThrownBy(started::exitValue)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("WaitForSingleObject failed with status -1, error 6");

        // Exited (WAIT_OBJECT_0) with GetExitCodeProcess failure
        kernel.waitResult = WAIT_OBJECT_0;
        kernel.exitCodeResult = 0;
        kernel.exitCodeError = 5;
        assertThat(started.isAlive()).isFalse();
        assertThatThrownBy(started::exitValue)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("GetExitCodeProcess failed with error 5");

        // Exited with STILL_ACTIVE value (259) and exit code 0
        kernel.exitCodeResult = 1;
        kernel.exitCodeValue = 259;
        assertThat(started.exitValue()).isEqualTo(259);
        kernel.exitCodeValue = 0;
        assertThat(started.exitValue()).isZero();

        // Idempotent close calls CloseHandle(hProcess) exactly once; post-close queries do not call kernel
        int waitsBeforeClose = kernel.waitCalls;
        started.close();
        started.close();
        assertThat(kernel.closedHandles)
                .containsExactly(THREAD_HANDLE_ID, LOG_HANDLE_ID, NUL_HANDLE_ID, PROCESS_HANDLE_ID);
        assertThat(started.isAlive()).isFalse();
        assertThat(kernel.waitCalls).isEqualTo(waitsBeforeClose);
        assertThatThrownBy(started::exitValue)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("process handle already closed");

        // CloseHandle failure on StartedProcess.close() throws IllegalStateException with IOException cause
        FakeKernel32 closeFailKernel = new FakeKernel32();
        WindowsIsolatedProcess.StartedProcess failingClose = WindowsIsolatedProcess.spawn(
                closeFailKernel, List.of("java"), work, logFile);
        closeFailKernel.failCloseHandles.add(PROCESS_HANDLE_ID);
        assertThatThrownBy(failingClose::close)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("failed closing Windows process handle")
                .hasCauseInstanceOf(IOException.class);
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

    @Test
    @DisplayName("RHS-17 whether an ended process has let go of what it held is told by its process object: no object or a live process (a later one with the number) is let go at once, an ended one is waited for up to the time given (0 at least), and the object is always closed")
    void anEndedProcessIsWaitedForUntilItsObjectIsSignalled() {
        FakeKernel32 none = new FakeKernel32();
        assertThat(WindowsIsolatedProcess.awaitReleased(none, 42L, 1_000)).as("no process object").isTrue();
        assertThat(none.waitCalls).isZero();
        assertThat(none.openProcessAccess).as("SYNCHRONIZE and PROCESS_QUERY_LIMITED_INFORMATION").isEqualTo(0x00101000);

        FakeKernel32 live = withProcess();
        live.exitCodeValue = 259;
        assertThat(WindowsIsolatedProcess.awaitReleased(live, 42L, 1_000)).as("a live process with the number").isTrue();
        assertThat(live.waitCalls).isZero();
        assertThat(live.closedHandles).containsExactly(PROCESS_HANDLE_ID);

        FakeKernel32 signalled = withProcess();
        signalled.exitCodeValue = 1;
        signalled.waitResult = WAIT_OBJECT_0;
        assertThat(WindowsIsolatedProcess.awaitReleased(signalled, 42L, -5)).as("an ended process, gone in full").isTrue();
        assertThat(signalled.waitMillis).as("a spent wait is a look, not a negative time").isZero();
        assertThat(signalled.closedHandles).containsExactly(PROCESS_HANDLE_ID);

        FakeKernel32 holding = withProcess();
        holding.exitCodeValue = 1;
        assertThat(WindowsIsolatedProcess.awaitReleased(holding, 42L, Long.MAX_VALUE)).as("an ended process that still holds")
                .isFalse();
        assertThat(holding.waitMillis).isEqualTo(Integer.MAX_VALUE);
        assertThat(holding.closedHandles).containsExactly(PROCESS_HANDLE_ID);

        FakeKernel32 unknown = withProcess();
        unknown.exitCodeResult = 0;
        unknown.waitResult = WAIT_OBJECT_0;
        assertThat(WindowsIsolatedProcess.awaitReleased(unknown, 42L, 300)).as("an exit code that cannot be read: the object is "
                + "waited for").isTrue();
        assertThat(unknown.waitMillis).isEqualTo(300);
    }

    private static FakeKernel32 withProcess() {
        FakeKernel32 kernel = new FakeKernel32();
        kernel.openProcessResult = Pointer.createConstant(PROCESS_HANDLE_ID);
        return kernel;
    }

    private static final class FakeKernel32 implements WindowsIsolatedProcess.Kernel32 {

        Pointer nulHandle = Pointer.createConstant(NUL_HANDLE_ID);
        int nulError = 5;
        Pointer logHandle = Pointer.createConstant(LOG_HANDLE_ID);
        int logError = 3;
        int sizeQueryResult;
        int sizeQueryError = ERROR_INSUFFICIENT_BUFFER;
        long attrListBytes = 48L;
        int initAttrListResult = 1;
        int initAttrListError = 8;
        int updateAttrResult = 1;
        int updateAttrError = 87;
        RuntimeException deleteAttrException;
        int createProcessResult = 1;
        int createProcessError = 2;
        Pointer processHandle = Pointer.createConstant(PROCESS_HANDLE_ID);
        Pointer threadHandle = Pointer.createConstant(THREAD_HANDLE_ID);
        int waitResult = WAIT_TIMEOUT;
        int waitError = 6;
        int exitCodeResult = 1;
        int exitCodeValue;
        int exitCodeError = 5;
        int closeError = 6;

        final Set<Long> failCloseHandles = new HashSet<>();
        final Set<Long> throwOnCloseHandles = new HashSet<>();
        final List<Long> closedHandles = new ArrayList<>();
        int deleteAttrCalls;
        int waitCalls;
        int waitMillis;
        int openProcessAccess;
        Pointer openProcessResult;
        String capturedCommandLine;
        String capturedWorkDir;
        WindowsIsolatedProcess.StartupInfoExW capturedStartupInfo;

        @Override
        public Pointer CreateFileW(
                Pointer lpFileName,
                int dwDesiredAccess,
                int dwShareMode,
                WindowsIsolatedProcess.SecurityAttributes lpSecurityAttributes,
                int dwCreationDisposition,
                int dwFlagsAndAttributes,
                Pointer hTemplateFile) {
            String path = lpFileName.getWideString(0);
            if ("NUL".equals(path)) {
                Native.setLastError(nulError);
                return nulHandle;
            }
            Native.setLastError(logError);
            return logHandle;
        }

        @Override
        public int InitializeProcThreadAttributeList(
                Pointer lpAttributeList,
                int dwAttributeCount,
                int dwFlags,
                Pointer lpSize) {
            if (Pointer.nativeValue(lpAttributeList) == 0L) {
                if (Native.POINTER_SIZE == Long.BYTES) {
                    lpSize.setLong(0, attrListBytes);
                } else {
                    lpSize.setInt(0, (int) attrListBytes);
                }
                Native.setLastError(sizeQueryError);
                return sizeQueryResult;
            }
            Native.setLastError(initAttrListError);
            return initAttrListResult;
        }

        @Override
        public int UpdateProcThreadAttribute(
                Pointer lpAttributeList,
                int dwFlags,
                WindowsIsolatedProcess.SizeT attribute,
                Pointer lpValue,
                WindowsIsolatedProcess.SizeT cbSize,
                Pointer lpPreviousValue,
                Pointer lpReturnSize) {
            Native.setLastError(updateAttrError);
            return updateAttrResult;
        }

        @Override
        public void DeleteProcThreadAttributeList(Pointer lpAttributeList) {
            deleteAttrCalls++;
            if (deleteAttrException != null) {
                throw deleteAttrException;
            }
        }

        @Override
        public int CreateProcessW(
                Pointer lpApplicationName,
                Pointer lpCommandLine,
                Pointer lpProcessAttributes,
                Pointer lpThreadAttributes,
                int bInheritHandles,
                int dwCreationFlags,
                Pointer lpEnvironment,
                Pointer lpCurrentDirectory,
                WindowsIsolatedProcess.StartupInfoExW lpStartupInfo,
                WindowsIsolatedProcess.ProcessInformation lpProcessInformation) {
            capturedCommandLine = lpCommandLine.getWideString(0);
            capturedWorkDir = lpCurrentDirectory.getWideString(0);
            capturedStartupInfo = lpStartupInfo;
            if (createProcessResult == 0) {
                Native.setLastError(createProcessError);
                return 0;
            }
            lpProcessInformation.hProcess = processHandle;
            lpProcessInformation.hThread = threadHandle;
            lpProcessInformation.dwProcessId = 4242;
            lpProcessInformation.dwThreadId = 4243;
            return 1;
        }

        @Override
        public Pointer OpenProcess(int dwDesiredAccess, int bInheritHandle, int dwProcessId) {
            openProcessAccess = dwDesiredAccess;
            return openProcessResult;
        }

        @Override
        public int WaitForSingleObject(Pointer hHandle, int dwMilliseconds) {
            waitMillis = dwMilliseconds;
            waitCalls++;
            Native.setLastError(waitError);
            return waitResult;
        }

        @Override
        public int GetExitCodeProcess(Pointer hProcess, IntByReference lpExitCode) {
            if (exitCodeResult == 0) {
                Native.setLastError(exitCodeError);
                return 0;
            }
            lpExitCode.setValue(exitCodeValue);
            return 1;
        }

        @Override
        public int CloseHandle(Pointer hObject) {
            long id = Pointer.nativeValue(hObject);
            closedHandles.add(id);
            if (throwOnCloseHandles.contains(id)) {
                throw new IllegalStateException("close boom");
            }
            if (failCloseHandles.contains(id)) {
                Native.setLastError(closeError);
                return 0;
            }
            return 1;
        }
    }
}
