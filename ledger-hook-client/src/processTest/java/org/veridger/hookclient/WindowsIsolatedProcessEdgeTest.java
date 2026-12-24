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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.Waits;
import java.time.Duration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Edge, argument-quoting, Win32 failure-path, error-cleanup, and handle-isolation tests for {@link WindowsIsolatedProcess}. */
@VeridgerKind("CLI")
class WindowsIsolatedProcessEdgeTest {

    private static final int ERROR_INSUFFICIENT_BUFFER = 122;
    private static final int WAIT_OBJECT_0 = 0x00000000;
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final int WAIT_FAILED = 0xFFFFFFFF;
    /** The offset of {@code hStdInput} in {@code STARTUPINFOW}; the other two handles and the attribute list follow it. */
    private static final long STANDARD_INPUT = Native.POINTER_SIZE == Long.BYTES ? 80 : 56;

    private static final long NUL_HANDLE_ID = 0x1001L;
    private static final long LOG_HANDLE_ID = 0x1002L;
    private static final long PROCESS_HANDLE_ID = 0x1003L;
    private static final long THREAD_HANDLE_ID = 0x1004L;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1446")
    @Test
    @DisplayName("SizeT default and value constructors preserve unsigned pointer-width values")
    void sizeTConstructorsPreserveValues() {
        WindowsIsolatedProcess.SizeT zero = new WindowsIsolatedProcess.SizeT();
        WindowsIsolatedProcess.SizeT handleListAttribute = new WindowsIsolatedProcess.SizeT(0x00020002L);
        assertThat(zero.longValue()).isZero();
        assertThat(handleListAttribute.longValue()).isEqualTo(0x00020002L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1590")
    @Test
    @DisplayName("Spawn rejects an empty command before native calls")
    void spawnRejectsAnEmptyCommand(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");
        assertThatThrownBy(() -> spawnExpectingFailure(List.of(), work, logFile))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1447")
    @Test
    @DisplayName("Spawn reports IOException when kernel32 native boundary is unavailable on this host")
    void spawnReportsIoExceptionWhenKernel32Unavailable(@TempDir Path work) {
        Assumptions.assumeFalse(WindowsIsolatedProcess.isSupported(), "requires a host without kernel32");
        Path logFile = work.resolve("resident.log");

        assertThatThrownBy(() -> spawnExpectingFailure(List.of("cmd.exe"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("kernel32");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1591")
    @Test
    @DisplayName("Only a missing kernel32 makes the native boundary unsupported; any other failure of the link is thrown")
    void onlyAMissingLibraryMakesTheBoundaryUnsupported() {
        assertThat(WindowsIsolatedProcess.linkKernel32(() -> {
            throw new UnsatisfiedLinkError("Unable to load library 'kernel32'");
        })).isNull();
        IllegalStateException fault = new IllegalStateException("a fault of the mapping");
        assertThatThrownBy(() -> WindowsIsolatedProcess.linkKernel32(() -> {
            throw fault;
        })).isSameAs(fault);
        FakeKernel32 linked = new FakeKernel32();
        assertThat(WindowsIsolatedProcess.linkKernel32(() -> linked)).isSameAs(linked);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1448")
    @Test
    @DisplayName("Fake kernel CreateFileW failures cover null, zero, and negative-one invalid handle boundaries and release opened NUL handle")
    void fakeKernelCreateFileFailuresAndInvalidHandleBoundaries(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");

        for (@Nullable Pointer invalid : new @Nullable Pointer[] {null, Pointer.createConstant(0L), Pointer.createConstant(-1L)}) {
            FakeKernel32 nulFail = new FakeKernel32();
            nulFail.nulHandle = invalid;
            nulFail.nulError = 5;
            assertThatThrownBy(() -> spawnExpectingFailure(nulFail, List.of("java", "-version"), work, logFile))
                    .isInstanceOf(IOException.class)
                    .hasMessage("CreateFileW(NUL) failed with error 5");
            assertThat(nulFail.closedHandles).isEmpty();
            assertThat(nulFail.deleteAttrCalls).isZero();
        }

        FakeKernel32 logFail = new FakeKernel32();
        logFail.logHandle = Pointer.createConstant(-1L);
        logFail.logError = 3;
        assertThatThrownBy(() -> spawnExpectingFailure(logFail, List.of("java", "-version"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateFileW(")
                .hasMessageContaining("failed with error 3");
        assertThat(logFail.closedHandles).containsExactly(NUL_HANDLE_ID);
        assertThat(logFail.deleteAttrCalls).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1449")
    @Test
    @DisplayName("Fake kernel attribute-list and CreateProcessW failures report Win32 errors and release all acquired resources")
    void fakeKernelAttributeListAndCreateProcessFailuresCleanUpResources(@TempDir Path work) {
        Path logFile = work.resolve("resident.log");

        // 1st InitializeProcThreadAttributeList fails with an error other than ERROR_INSUFFICIENT_BUFFER
        FakeKernel32 sizeQueryErr = new FakeKernel32();
        sizeQueryErr.sizeQueryResult = 0;
        sizeQueryErr.sizeQueryError = 87;
        assertThatThrownBy(() -> spawnExpectingFailure(sizeQueryErr, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("InitializeProcThreadAttributeList failed with error 87");
        assertThat(sizeQueryErr.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
        assertThat(sizeQueryErr.deleteAttrCalls).isZero();

        // 1st InitializeProcThreadAttributeList returns invalid non-positive size
        FakeKernel32 zeroSize = new FakeKernel32();
        zeroSize.attrListBytes = 0L;
        assertThatThrownBy(() -> spawnExpectingFailure(zeroSize, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("InitializeProcThreadAttributeList returned invalid size 0");
        assertThat(zeroSize.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);

        // 1st call returns non-zero (success), 2nd InitializeProcThreadAttributeList fails
        FakeKernel32 secondInitFail = new FakeKernel32();
        secondInitFail.sizeQueryResult = 1;
        secondInitFail.initAttrListResult = 0;
        secondInitFail.initAttrListError = 8;
        assertThatThrownBy(() -> spawnExpectingFailure(secondInitFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("InitializeProcThreadAttributeList failed with error 8");
        assertThat(secondInitFail.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
        assertThat(secondInitFail.deleteAttrCalls).isZero();

        // UpdateProcThreadAttribute fails -> deletes attribute list and closes handles
        FakeKernel32 updateFail = new FakeKernel32();
        updateFail.updateAttrResult = 0;
        updateFail.updateAttrError = 87;
        assertThatThrownBy(() -> spawnExpectingFailure(updateFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("UpdateProcThreadAttribute failed with error 87");
        assertThat(updateFail.deleteAttrCalls).isEqualTo(1);
        assertThat(updateFail.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);

        // CreateProcessW fails -> deletes attribute list and closes handles
        FakeKernel32 createFail = new FakeKernel32();
        createFail.createProcessResult = 0;
        createFail.createProcessError = 2;
        assertThatThrownBy(() -> spawnExpectingFailure(createFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CreateProcessW failed with error 2");
        assertThat(createFail.deleteAttrCalls).isEqualTo(1);
        assertThat(createFail.closedHandles).containsExactly(LOG_HANDLE_ID, NUL_HANDLE_ID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1450")
    @Test
    @DisplayName("Fake kernel post-CreateProcessW and SpawnResources cleanup errors close process handle best-effort and record suppressed failures")
    void fakeKernelPostCreateProcessCleanupAndResourceReleaseErrors(@TempDir Path work) throws IOException {
        Path logFile = work.resolve("resident.log");

        // Closing thread handle fails with IOException -> closes process handle cleanly
        FakeKernel32 threadCloseFail = new FakeKernel32();
        threadCloseFail.failCloseHandles.add(THREAD_HANDLE_ID);
        assertThatThrownBy(() -> spawnExpectingFailure(threadCloseFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CloseHandle failed with error 6")
                .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
        assertThat(threadCloseFail.closedHandles)
                .containsExactly(THREAD_HANDLE_ID, LOG_HANDLE_ID, NUL_HANDLE_ID, PROCESS_HANDLE_ID);

        // Closing thread handle fails AND best-effort close of process handle also fails -> suppressed recorded
        FakeKernel32 bothCloseFail = new FakeKernel32();
        bothCloseFail.failCloseHandles.add(THREAD_HANDLE_ID);
        bothCloseFail.failCloseHandles.add(PROCESS_HANDLE_ID);
        assertThatThrownBy(() -> spawnExpectingFailure(bothCloseFail, List.of("java"), work, logFile))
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
        assertThatThrownBy(() -> spawnExpectingFailure(runtimeThreadFail, List.of("java"), work, logFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("close boom");
        assertThat(runtimeThreadFail.closedHandles).contains(PROCESS_HANDLE_ID);

        // SpawnResources.close() throws IOException when closing log handle fails
        FakeKernel32 logCloseFail = new FakeKernel32();
        logCloseFail.failCloseHandles.add(LOG_HANDLE_ID);
        assertThatThrownBy(() -> spawnExpectingFailure(logCloseFail, List.of("java"), work, logFile))
                .isInstanceOf(IOException.class)
                .hasMessage("CloseHandle failed with error 6");
        assertThat(logCloseFail.closedHandles)
                .containsExactly(THREAD_HANDLE_ID, LOG_HANDLE_ID, NUL_HANDLE_ID, PROCESS_HANDLE_ID);

        // SpawnResources.close() records RuntimeException from DeleteProcThreadAttributeList plus suppressed close failures
        FakeKernel32 multiReleaseFail = new FakeKernel32();
        multiReleaseFail.deleteAttrException = new IllegalStateException("delete attr boom");
        multiReleaseFail.failCloseHandles.add(LOG_HANDLE_ID);
        multiReleaseFail.failCloseHandles.add(NUL_HANDLE_ID);
        assertThatThrownBy(() -> spawnExpectingFailure(multiReleaseFail, List.of("java"), work, logFile))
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1451")
    @Test
    @DisplayName("Fake kernel StartedProcess covers liveness, exit codes including 259, WaitForSingleObject and GetExitCodeProcess errors, and idempotent or failing close")
    void fakeKernelStartedProcessLifecycleAndErrorBranches(@TempDir Path work) throws IOException {
        Path logFile = work.resolve("resident.log");
        FakeKernel32 kernel = new FakeKernel32();

        WindowsIsolatedProcess.StartedProcess started = WindowsIsolatedProcess.spawn(
                kernel, List.of("java", "-jar", "resident app.jar"), work, logFile);

        assertThat(kernel.capturedCommandLine).isEqualTo("java -jar \"resident app.jar\"");
        assertThat(kernel.capturedWorkDir).isEqualTo(work.toAbsolutePath().normalize().toString());
        assertThat(kernel.standardHandles).containsExactly(NUL_HANDLE_ID, LOG_HANDLE_ID, LOG_HANDLE_ID);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1452")
    @Test
    @DisplayName("Spawn fails with CreateFileW IOException when log file parent directory does not exist and releases opened NUL handle")
    void spawnFailsWhenLogFileCannotBeOpened(@TempDir Path work) {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path missingLog = work.resolve("no-such-directory").resolve("resident.log");

        assertThatThrownBy(() -> spawnExpectingFailure(List.of("cmd.exe", "/c", "exit /b 0"), work, missingLog))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateFileW")
                .hasMessageContaining("error");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1453")
    @Test
    @DisplayName("Spawn fails with CreateProcessW IOException when working directory does not exist")
    void spawnFailsWhenWorkingDirectoryDoesNotExist(@TempDir Path work) {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path missingWorkDir = work.resolve("missing-workdir");
        Path logFile = work.resolve("resident.log");

        assertThatThrownBy(() -> spawnExpectingFailure(
                List.of("cmd.exe", "/c", "exit /b 0"), missingWorkDir, logFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("CreateProcessW")
                .hasMessageContaining("error");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1454")
    @Test
    @DisplayName("Spawn appends to an existing log file without truncating prior content and isolates stdin to NUL")
    void spawnAppendsToExistingLogAndIsolatesStdin(@TempDir Path work) throws IOException, InterruptedException {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "requires an ACL host");
        Path logFile = work.resolve("append.log");
        Files.writeString(logFile, "prior-entry\n", StandardCharsets.UTF_8);

        try (ResidentLauncher.StartedResident started = WindowsIsolatedProcess.spawn(
                List.of("cmd.exe", "/c", "set /p unused= & echo appended-entry & exit /b 0"), work, logFile)) {
            Waits.until(Duration.ofSeconds(10), () -> !started.isAlive());
            assertThat(started.isAlive()).as("child finished without blocking on stdin").isFalse();
            assertThat(started.exitValue()).isZero();
        }

        String logged = Files.readString(logFile, StandardCharsets.UTF_8);
        assertThat(logged).contains("prior-entry").contains("appended-entry");
    }

    /** Spawns a process where the call must fail; a process it starts after all is closed again. */
    private static void spawnExpectingFailure(List<String> command, Path workingDirectory, Path logFile)
            throws IOException {
        try (var _ = WindowsIsolatedProcess.spawn(command, workingDirectory, logFile)) {
            throw new AssertionError("spawn started a process instead of failing");
        }
    }

    /** Spawns through the fake kernel where the call must fail; a process it starts after all is closed again. */
    private static void spawnExpectingFailure(FakeKernel32 kernel, List<String> command, Path workingDirectory,
            Path logFile) throws IOException {
        try (var _ = WindowsIsolatedProcess.spawn(kernel, command, workingDirectory, logFile)) {
            throw new AssertionError("spawn started a process instead of failing");
        }
    }

    /**
     * A kernel of the test. It gives the results that a test sets, and it holds every call to the arguments that the start of the
     * resident program must make it with: only then do they stand for the calls of a real start.
     */
    private static final class FakeKernel32 implements WindowsIsolatedProcess.Kernel32 {

        @Nullable Pointer nulHandle = Pointer.createConstant(NUL_HANDLE_ID);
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
        @Nullable RuntimeException deleteAttrException;
        int createProcessResult = 1;
        int createProcessError = 2;
        @Nullable Pointer threadHandle = Pointer.createConstant(THREAD_HANDLE_ID);
        int waitResult = WAIT_TIMEOUT;
        int waitError = 6;
        int exitCodeResult = 1;
        int exitCodeValue;
        int exitCodeError = 5;

        final Set<Long> failCloseHandles = new HashSet<>();
        final Set<Long> throwOnCloseHandles = new HashSet<>();
        final List<Long> closedHandles = new ArrayList<>();
        int deleteAttrCalls;
        int waitCalls;
        long attributeList;
        @Nullable String capturedCommandLine;
        @Nullable String capturedWorkDir;
        List<Long> standardHandles = List.of();

        @Override
        public @Nullable Pointer CreateFileW(
                Pointer lpFileName,
                int dwDesiredAccess,
                int dwShareMode,
                WindowsIsolatedProcess.SecurityAttributes lpSecurityAttributes,
                int dwCreationDisposition,
                int dwFlagsAndAttributes,
                @Nullable Pointer hTemplateFile) {
            assertThat(dwShareMode).as("shared for read, write and delete").isEqualTo(0x7);
            assertThat(lpSecurityAttributes.getInt(0)).as("nLength").isEqualTo(3 * Native.POINTER_SIZE);
            assertThat(lpSecurityAttributes.getPointer(Native.POINTER_SIZE)).as("the default security descriptor").isNull();
            assertThat(lpSecurityAttributes.getInt(2L * Native.POINTER_SIZE)).as("an inheritable handle").isEqualTo(1);
            assertThat(dwFlagsAndAttributes).as("a normal file").isEqualTo(0x80);
            assertThat(hTemplateFile).isNull();
            String path = lpFileName.getWideString(0);
            if ("NUL".equals(path)) {
                assertThat(dwDesiredAccess).as("NUL is read").isEqualTo(0x80000000);
                assertThat(dwCreationDisposition).as("NUL is opened as it is").isEqualTo(3);
                Native.setLastError(nulError);
                return nulHandle;
            }
            assertThat(dwDesiredAccess).as("the log is appended to").isEqualTo(0x00100004);
            assertThat(dwCreationDisposition).as("the log is made when it is missing").isEqualTo(4);
            Native.setLastError(logError);
            return logHandle;
        }

        @Override
        public int InitializeProcThreadAttributeList(
                @Nullable Pointer lpAttributeList,
                int dwAttributeCount,
                int dwFlags,
                Pointer lpSize) {
            assertThat(dwAttributeCount).as("the list of the handles is the one attribute").isEqualTo(1);
            assertThat(dwFlags).isZero();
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
            attributeList = Pointer.nativeValue(lpAttributeList);
            return initAttrListResult;
        }

        @Override
        public int UpdateProcThreadAttribute(
                Pointer lpAttributeList,
                int dwFlags,
                WindowsIsolatedProcess.SizeT attribute,
                Pointer lpValue,
                WindowsIsolatedProcess.SizeT cbSize,
                @Nullable Pointer lpPreviousValue,
                @Nullable Pointer lpReturnSize) {
            assertThat(Pointer.nativeValue(lpAttributeList)).as("the initialized list").isEqualTo(attributeList);
            assertThat(dwFlags).isZero();
            assertThat(attribute.longValue()).as("PROC_THREAD_ATTRIBUTE_HANDLE_LIST").isEqualTo(0x00020002L);
            assertThat(cbSize.longValue()).as("two handles").isEqualTo(2L * Native.POINTER_SIZE);
            assertThat(Pointer.nativeValue(lpValue.getPointer(0))).as("the first handle inherited").isEqualTo(NUL_HANDLE_ID);
            assertThat(Pointer.nativeValue(lpValue.getPointer(Native.POINTER_SIZE))).as("the second one").isEqualTo(LOG_HANDLE_ID);
            assertThat(lpPreviousValue).isNull();
            assertThat(lpReturnSize).isNull();
            Native.setLastError(updateAttrError);
            return updateAttrResult;
        }

        @Override
        public void DeleteProcThreadAttributeList(Pointer lpAttributeList) {
            assertThat(Pointer.nativeValue(lpAttributeList)).as("the initialized list").isEqualTo(attributeList);
            deleteAttrCalls++;
            RuntimeException failure = deleteAttrException;
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public int CreateProcessW(
                @Nullable Pointer lpApplicationName,
                Pointer lpCommandLine,
                @Nullable Pointer lpProcessAttributes,
                @Nullable Pointer lpThreadAttributes,
                int bInheritHandles,
                int dwCreationFlags,
                @Nullable Pointer lpEnvironment,
                Pointer lpCurrentDirectory,
                WindowsIsolatedProcess.StartupInfoEx lpStartupInfo,
                WindowsIsolatedProcess.ProcessInformation lpProcessInformation) {
            assertThat(lpApplicationName).as("the program is the first word of the command line").isNull();
            assertThat(lpProcessAttributes).isNull();
            assertThat(lpThreadAttributes).isNull();
            assertThat(bInheritHandles).as("the handles of the list are inherited").isEqualTo(1);
            assertThat(dwCreationFlags).as("EXTENDED_STARTUPINFO_PRESENT and CREATE_NO_WINDOW").isEqualTo(0x08080000);
            assertThat(lpEnvironment).as("the environment of the caller").isNull();
            capturedCommandLine = lpCommandLine.getWideString(0);
            capturedWorkDir = lpCurrentDirectory.getWideString(0);
            standardHandles = List.of(handleAt(lpStartupInfo, 0), handleAt(lpStartupInfo, 1), handleAt(lpStartupInfo, 2));
            assertThat(handleAt(lpStartupInfo, 3)).as("the initialized list").isEqualTo(attributeList);
            if (createProcessResult == 0) {
                Native.setLastError(createProcessError);
                return 0;
            }
            lpProcessInformation.setPointer(0, Pointer.createConstant(PROCESS_HANDLE_ID));
            lpProcessInformation.setPointer(Native.POINTER_SIZE, threadHandle);
            lpProcessInformation.setInt(2L * Native.POINTER_SIZE, 4242);
            lpProcessInformation.setInt(2L * Native.POINTER_SIZE + Integer.BYTES, 4243);
            return 1;
        }

        /** The pointer at this place from {@code hStdInput} on. */
        private static long handleAt(Pointer startupInfo, int place) {
            return Pointer.nativeValue(startupInfo.getPointer(STANDARD_INPUT + (long) place * Native.POINTER_SIZE));
        }

        @Override
        public int WaitForSingleObject(Pointer hHandle, int dwMilliseconds) {
            assertThat(Pointer.nativeValue(hHandle)).as("the handle of the process").isEqualTo(PROCESS_HANDLE_ID);
            assertThat(dwMilliseconds).as("a look, not a wait").isZero();
            waitCalls++;
            Native.setLastError(waitError);
            return waitResult;
        }

        @Override
        public int GetExitCodeProcess(Pointer hProcess, IntByReference lpExitCode) {
            assertThat(Pointer.nativeValue(hProcess)).as("the handle of the process").isEqualTo(PROCESS_HANDLE_ID);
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
                Native.setLastError(6);
                return 0;
            }
            return 1;
        }
    }
}
