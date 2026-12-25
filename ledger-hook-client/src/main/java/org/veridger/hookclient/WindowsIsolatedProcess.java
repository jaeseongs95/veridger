// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import com.sun.jna.IntegerType;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.io.Serial;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Starts the detached resident hook program on Windows with an explicit inheritable handle list
 * ({@code CreateProcessW} + {@code STARTUPINFOEXW} + {@code PROC_THREAD_ATTRIBUTE_HANDLE_LIST}). The program inherits only
 * NUL for standard input and the state folder log file for standard output/error, never extra pipe handles held by an
 * enclosing caller.
 *
 * <p>Package-private and reached only by {@link ResidentLauncher}; {@link #isSupported()} directly probes whether the
 * {@code kernel32} native boundary can be loaded rather than guessing from file-system views. Uses JNA core
 * ({@code StdCallLibrary}) to invoke Win32 {@code kernel32} functions without {@code jna-platform} or
 * {@code java.lang.foreign}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class WindowsIsolatedProcess {

    private static final int GENERIC_READ = 0x80000000;
    private static final int FILE_APPEND_DATA = 0x00000004;
    private static final int SYNCHRONIZE = 0x00100000;
    private static final int FILE_SHARE_ALL = 0x00000001 | 0x00000002 | 0x00000004;
    private static final int OPEN_EXISTING = 3;
    private static final int OPEN_ALWAYS = 4;
    private static final int FILE_ATTRIBUTE_NORMAL = 0x00000080;

    private static final int STARTF_USESTDHANDLES = 0x00000100;
    private static final int EXTENDED_STARTUPINFO_PRESENT = 0x00080000;
    private static final int CREATE_NO_WINDOW = 0x08000000;
    private static final int CREATE_UNICODE_ENVIRONMENT = 0x00000400;
    private static final long PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x00020002L;

    private static final int ERROR_INSUFFICIENT_BUFFER = 122;
    private static final int WAIT_OBJECT_0 = 0x00000000;
    private static final int WAIT_TIMEOUT = 0x00000102;

    /**
     * Win32 {@code SECURITY_ATTRIBUTES} that lets a child process inherit the opened handle. The security descriptor between the
     * length and the flag stays null: the handle gets the default one.
     */
    static final class SecurityAttributes extends Memory {

        SecurityAttributes() {
            super(3L * Native.POINTER_SIZE);
            clear();
            setInt(0, (int) size());
            setInt(2L * Native.POINTER_SIZE, 1);
        }
    }

    /**
     * Win32 {@code STARTUPINFOEXW} that gives a process its standard handles and the list of the handles that it inherits. The
     * members that place a window (desktop, title, position, size, colors) and the reserved ones stay zero, as Win32 asks of
     * members that are not used.
     */
    static final class StartupInfoEx extends Memory {

        /** {@code dwFlags}, after the length, the three texts and the seven numbers of the window. */
        private static final long FLAGS = 4L * Native.POINTER_SIZE + 7L * Integer.BYTES;
        /** {@code hStdInput}, after the flags, one more number and the reserved pointer on its boundary. */
        private static final long STANDARD_INPUT = pointerBoundary(FLAGS + 2L * Integer.BYTES) + Native.POINTER_SIZE;
        private static final long STANDARD_OUTPUT = STANDARD_INPUT + Native.POINTER_SIZE;
        private static final long STANDARD_ERROR = STANDARD_OUTPUT + Native.POINTER_SIZE;
        /** {@code lpAttributeList}, the one member beyond {@code STARTUPINFOW}. */
        private static final long ATTRIBUTE_LIST = STANDARD_ERROR + Native.POINTER_SIZE;

        StartupInfoEx(Pointer input, Pointer output, Pointer error, Pointer attributeList) {
            super(ATTRIBUTE_LIST + Native.POINTER_SIZE);
            clear();
            setInt(0, (int) size());
            setInt(FLAGS, STARTF_USESTDHANDLES);
            setPointer(STANDARD_INPUT, input);
            setPointer(STANDARD_OUTPUT, output);
            setPointer(STANDARD_ERROR, error);
            setPointer(ATTRIBUTE_LIST, attributeList);
        }

        private static long pointerBoundary(long offset) {
            return (offset + Native.POINTER_SIZE - 1) / Native.POINTER_SIZE * Native.POINTER_SIZE;
        }
    }

    /**
     * Win32 {@code PROCESS_INFORMATION} that {@code CreateProcessW} fills in: the handles of the process and of its first thread,
     * then their two ids, which nothing here needs.
     */
    static final class ProcessInformation extends Memory {

        private static final long THREAD = Native.POINTER_SIZE;

        ProcessInformation() {
            super(2L * Native.POINTER_SIZE + 2L * Integer.BYTES);
            clear();
        }

        @Nullable Pointer process() {
            return getPointer(0);
        }

        @Nullable Pointer thread() {
            return getPointer(THREAD);
        }
    }

    /** Pointer-sized unsigned Win32 integer type ({@code SIZE_T} / {@code DWORD_PTR}). */
    public static final class SizeT extends IntegerType {

        @Serial
        private static final long serialVersionUID = 1L;

        public SizeT() {
            this(0L);
        }

        public SizeT(long value) {
            super(Native.POINTER_SIZE, value, true);
        }
    }

    /** Whether the Win32 {@code kernel32} boundary is available on this host. */
    static boolean isSupported() {
        return Functions.KERNEL32 != null;
    }

    /**
     * Spawns {@code command} with inherited handles strictly restricted to {@code NUL} (stdin) and {@code logFile}
     * (stdout and stderr), and with exactly these environment variables.
     */
    static ResidentLauncher.StartedResident spawn(List<String> command, Map<String, String> environment, Path workingDirectory,
            Path logFile) throws IOException {
        String commandLine = WindowsCommandLine.of(command);
        if (Functions.KERNEL32 == null) {
            throw new IOException("kernel32 native boundary is not available on this host");
        }
        return spawnFormatted(Functions.KERNEL32, commandLine, environment, workingDirectory, logFile);
    }

    /** Package-private seam allowing deterministic unit tests with a fake {@link Kernel32} implementation. */
    static StartedProcess spawn(Kernel32 kernel, List<String> command, Map<String, String> environment, Path workingDirectory,
            Path logFile) throws IOException {
        return spawnFormatted(kernel, WindowsCommandLine.of(command), environment, workingDirectory, logFile);
    }

    /** The block of the variables as {@code CreateProcessW} takes it: sorted by name, each with a NUL behind it, and one more. */
    private static Memory environmentBlock(Map<String, String> environment) {
        Map<String, String> sorted = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        sorted.putAll(environment);
        StringBuilder block = new StringBuilder();
        for (Map.Entry<String, String> variable : sorted.entrySet()) {
            block.append(variable.getKey()).append('=').append(variable.getValue()).append('\0');
        }
        // the text ends with one more NUL
        return toWideStringMemory(block.toString());
    }

    private static StartedProcess spawnFormatted(Kernel32 kernel, String commandLine, Map<String, String> environment,
            Path workingDirectory, Path logFile) throws IOException {
        String workDirText = workingDirectory.toAbsolutePath().normalize().toString();
        String logFileText = logFile.toAbsolutePath().normalize().toString();

        // the blocks close their resources in the reverse order: the attribute list, the log, NUL, and last the process, which
        // is closed only when the start failed (it is handed over otherwise); a failure of a close is added to the failure
        // that ended the block
        try (OwnedHandle process = new OwnedHandle(kernel)) {
            try (OwnedHandle nul = new OwnedHandle(kernel);
                    OwnedHandle log = new OwnedHandle(kernel);
                    AttributeList attributes = new AttributeList(kernel)) {
                SecurityAttributes sa = new SecurityAttributes();

                Pointer hNul = openFile(kernel, "NUL", GENERIC_READ, OPEN_EXISTING, sa);
                nul.hold(hNul);

                Pointer hLog = openFile(kernel, logFileText, FILE_APPEND_DATA | SYNCHRONIZE, OPEN_ALWAYS, sa);
                log.hold(hLog);

                Memory attrListSize = new Memory(Native.POINTER_SIZE);
                attrListSize.clear();
                int sizeQueryOk = kernel.InitializeProcThreadAttributeList(Pointer.NULL, 1, 0, attrListSize);
                int sizeQueryError = Native.getLastError();
                long requiredBytes = readSizeT(attrListSize);
                if (sizeQueryOk == 0 && sizeQueryError != ERROR_INSUFFICIENT_BUFFER) {
                    throw failure("InitializeProcThreadAttributeList", sizeQueryError);
                }
                if (requiredBytes <= 0) {
                    throw new IOException("InitializeProcThreadAttributeList returned invalid size " + requiredBytes);
                }
                Memory attrList = new Memory(requiredBytes);
                attrList.clear();
                if (kernel.InitializeProcThreadAttributeList(attrList, 1, 0, attrListSize) == 0) {
                    throw failure("InitializeProcThreadAttributeList", Native.getLastError());
                }
                attributes.initialized(attrList);

                // Deduplicated handle list: UpdateProcThreadAttribute rejects duplicate entries with ERROR_INVALID_PARAMETER.
                // Keep the buffer strongly reachable in the attribute list until DeleteProcThreadAttributeList runs.
                Memory handles = new Memory(2L * Native.POINTER_SIZE);
                handles.setPointer(0, hNul);
                handles.setPointer(Native.POINTER_SIZE, hLog);
                attributes.keep(handles);
                if (kernel.UpdateProcThreadAttribute(
                        attrList, 0, new SizeT(PROC_THREAD_ATTRIBUTE_HANDLE_LIST), handles,
                        new SizeT(handles.size()), Pointer.NULL, Pointer.NULL) == 0) {
                    throw failure("UpdateProcThreadAttribute", Native.getLastError());
                }

                StartupInfoEx startupInfoEx = new StartupInfoEx(hNul, hLog, hLog, attrList);

                Memory commandBuffer = toWideStringMemory(commandLine);
                Memory workDirBuffer = toWideStringMemory(workDirText);
                ProcessInformation processInfo = new ProcessInformation();
                if (kernel.CreateProcessW(
                        Pointer.NULL, commandBuffer, Pointer.NULL, Pointer.NULL, 1,
                        EXTENDED_STARTUPINFO_PRESENT | CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT, environmentBlock(environment),
                        workDirBuffer, startupInfoEx, processInfo) == 0) {
                    throw failure("CreateProcessW", Native.getLastError());
                }

                process.hold(processInfo.process());
                closeHandleChecked(kernel, processInfo.thread());
            }
            Pointer hProcess = process.handOver();
            if (hProcess == null) {
                throw new IOException("CreateProcessW gave no handle of the process");
            }
            return new StartedProcess(kernel, hProcess);
        }
    }

    private static Memory toWideStringMemory(String text) {
        Memory memory = new Memory((long) (text.length() + 1) * Native.WCHAR_SIZE);
        memory.setWideString(0, text);
        return memory;
    }

    private static Pointer openFile(Kernel32 kernel, String path, int desiredAccess, int creationDisposition,
            SecurityAttributes securityAttributes) throws IOException {
        Memory widePath = toWideStringMemory(path);
        Pointer handle = kernel.CreateFileW(
                widePath, desiredAccess, FILE_SHARE_ALL, securityAttributes,
                creationDisposition, FILE_ATTRIBUTE_NORMAL, Pointer.NULL);
        if (handle == null || isInvalidHandle(handle)) {
            throw failure("CreateFileW(" + path + ")", Native.getLastError());
        }
        return handle;
    }

    private static long readSizeT(Memory memory) {
        return Native.POINTER_SIZE == Long.BYTES
                ? memory.getLong(0)
                : Integer.toUnsignedLong(memory.getInt(0));
    }

    private static boolean isInvalidHandle(Pointer handle) {
        long address = Pointer.nativeValue(handle);
        return address == 0L || address == -1L
                || (Native.POINTER_SIZE == Integer.BYTES && (int) address == -1);
    }

    private static void closeHandleChecked(Kernel32 kernel, @Nullable Pointer handle) throws IOException {
        if (handle == null || Pointer.nativeValue(handle) == 0L) {
            return;
        }
        if (kernel.CloseHandle(handle) == 0) {
            throw failure("CloseHandle", Native.getLastError());
        }
    }

    private static IOException failure(String operation, int lastError) {
        return new IOException(operation + " failed with error " + lastError);
    }

    /** A Win32 handle that is closed at the end of its block, unless it was handed over to its next owner before. */
    @RequiredArgsConstructor
    private static final class OwnedHandle implements AutoCloseable {

        private final Kernel32 kernel;
        private @Nullable Pointer handle;

        void hold(@Nullable Pointer opened) {
            this.handle = opened;
        }

        /** The handle, which the block no longer closes. */
        @Nullable Pointer handOver() {
            Pointer held = handle;
            handle = null;
            return held;
        }

        @Override
        public void close() throws IOException {
            closeHandleChecked(kernel, handOver());
        }
    }

    /**
     * The attribute list of the start, once it is initialized, and the buffer of the handles that it points to, which must stay
     * reachable until the list is deleted.
     */
    @RequiredArgsConstructor
    private static final class AttributeList implements AutoCloseable {

        private final Kernel32 kernel;
        private @Nullable Memory list;
        private @Nullable Memory handles;

        void initialized(Memory initializedList) {
            this.list = initializedList;
        }

        void keep(Memory handleBuffer) {
            this.handles = handleBuffer;
        }

        @Override
        public void close() {
            Memory initialized = list;
            Memory kept = handles;
            list = null;
            handles = null;
            try (kept) {
                if (initialized != null) {
                    try (initialized) {
                        kernel.DeleteProcThreadAttributeList(initialized);
                    }
                }
            }
        }
    }

    @RequiredArgsConstructor
    static final class StartedProcess implements ResidentLauncher.StartedResident {

        private final Kernel32 kernel;
        private final Pointer processHandle;
        private final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public boolean isAlive() {
            if (closed.get()) {
                return false;
            }
            int status = kernel.WaitForSingleObject(processHandle, 0);
            if (status == WAIT_TIMEOUT) {
                return true;
            }
            if (status == WAIT_OBJECT_0) {
                return false;
            }
            throw new IllegalStateException("WaitForSingleObject failed with status " + status
                    + ", error " + Native.getLastError());
        }

        @Override
        public int exitValue() {
            if (closed.get()) {
                throw new IllegalStateException("process handle already closed");
            }
            int status = kernel.WaitForSingleObject(processHandle, 0);
            if (status == WAIT_TIMEOUT) {
                throw new IllegalThreadStateException("process has not exited");
            }
            if (status != WAIT_OBJECT_0) {
                throw new IllegalStateException("WaitForSingleObject failed with status " + status
                        + ", error " + Native.getLastError());
            }
            IntByReference code = new IntByReference();
            if (kernel.GetExitCodeProcess(processHandle, code) == 0) {
                throw new IllegalStateException("GetExitCodeProcess failed with error " + Native.getLastError());
            }
            return code.getValue();
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                closeHandleChecked(kernel, processHandle);
            } catch (IOException failure) {
                throw new IllegalStateException("failed closing Windows process handle", failure);
            }
        }
    }

    /** What links the {@code kernel32} functions; a seam for the tests of a host without them. */
    @FunctionalInterface
    interface Linker {
        Kernel32 link();
    }

    /**
     * The {@code kernel32} functions, or null on a host that has no {@code kernel32} to link ({@link UnsatisfiedLinkError}). Any
     * other failure is a fault of the program, not the absence of the functions, and is thrown.
     */
    static @Nullable Kernel32 linkKernel32(Linker linker) {
        try {
            return linker.link();
        } catch (UnsatisfiedLinkError unavailable) {
            return null;
        }
    }

    /**
     * Lazy native lookup holder so hosts where {@code /bin/sh} is executable never load {@code kernel32}. The Win32 call cannot
     * be avoided on Windows: {@code ProcessBuilder} of JDK 25 calls {@code CreateProcessW} with {@code bInheritHandles} TRUE
     * and no handle list, so the child inherits every inheritable handle of the caller, including the pipes of an enclosing
     * caller; only {@code PROC_THREAD_ATTRIBUTE_HANDLE_LIST} limits the inheritance, and the JDK offers no way to set it.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Functions {

        static final @Nullable Kernel32 KERNEL32 = linkKernel32(new NativeKernel32());
    }

    /** Links the {@code kernel32} of the host through JNA. */
    private static final class NativeKernel32 implements Linker {
        @Override
        public Kernel32 link() {
            return Native.load("kernel32", Kernel32.class);
        }
    }

    /** JNA {@code kernel32} mapping using the Win32 {@code __stdcall} calling convention. */
    interface Kernel32 extends StdCallLibrary {

        @Nullable Pointer CreateFileW(
                Pointer lpFileName,
                int dwDesiredAccess,
                int dwShareMode,
                SecurityAttributes lpSecurityAttributes,
                int dwCreationDisposition,
                int dwFlagsAndAttributes,
                @Nullable Pointer hTemplateFile);

        int InitializeProcThreadAttributeList(
                @Nullable Pointer lpAttributeList,
                int dwAttributeCount,
                int dwFlags,
                Pointer lpSize);

        int UpdateProcThreadAttribute(
                Pointer lpAttributeList,
                int dwFlags,
                SizeT attribute,
                Pointer lpValue,
                SizeT cbSize,
                @Nullable Pointer lpPreviousValue,
                @Nullable Pointer lpReturnSize);

        void DeleteProcThreadAttributeList(Pointer lpAttributeList);

        int CreateProcessW(
                @Nullable Pointer lpApplicationName,
                Pointer lpCommandLine,
                @Nullable Pointer lpProcessAttributes,
                @Nullable Pointer lpThreadAttributes,
                int bInheritHandles,
                int dwCreationFlags,
                @Nullable Pointer lpEnvironment,
                Pointer lpCurrentDirectory,
                StartupInfoEx lpStartupInfo,
                ProcessInformation lpProcessInformation);

        int WaitForSingleObject(Pointer hHandle, int dwMilliseconds);

        int GetExitCodeProcess(Pointer hProcess, IntByReference lpExitCode);

        int CloseHandle(Pointer hObject);
    }
}
