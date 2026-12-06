// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import com.sun.jna.IntegerType;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.veridger.files.FileKind;

/**
 * Starts the detached resident hook program on Windows with an explicit inheritable handle list
 * ({@code CreateProcessW} + {@code STARTUPINFOEXW} + {@code PROC_THREAD_ATTRIBUTE_HANDLE_LIST}) so it inherits only NUL
 * for standard input and the state folder log file for standard output/error, never extra pipe handles held by an
 * enclosing caller.
 *
 * <p>Package-private and reached only by {@link ResidentLauncher}; {@link #isSupported()} uses {@link FileKind} and never
 * loads {@code kernel32} on POSIX hosts. Uses JNA core ({@code StdCallLibrary}) to invoke Win32 {@code kernel32}
 * functions without {@code jna-platform} or {@code java.lang.foreign}.
 */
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
    private static final long PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x00020002L;

    private static final int ERROR_INSUFFICIENT_BUFFER = 122;
    private static final int WAIT_OBJECT_0 = 0x00000000;
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final int PROCESS_QUERY_LIMITED_INFORMATION = 0x00001000;
    private static final int STILL_ACTIVE = 259;

    private WindowsIsolatedProcess() {}

    /** Win32 {@code SECURITY_ATTRIBUTES} structure. */
    @Structure.FieldOrder({"nLength", "lpSecurityDescriptor", "bInheritHandle"})
    public static class SecurityAttributes extends Structure {

        public int nLength;
        public Pointer lpSecurityDescriptor;
        public int bInheritHandle;
    }

    /** Win32 {@code STARTUPINFOW} structure. */
    @Structure.FieldOrder({
            "cb", "lpReserved", "lpDesktop", "lpTitle", "dwX", "dwY", "dwXSize", "dwYSize",
            "dwXCountChars", "dwYCountChars", "dwFillAttribute", "dwFlags", "wShowWindow", "cbReserved2",
            "lpReserved2", "hStdInput", "hStdOutput", "hStdError"
    })
    public static class StartupInfoW extends Structure {

        public int cb;
        public Pointer lpReserved;
        public Pointer lpDesktop;
        public Pointer lpTitle;
        public int dwX;
        public int dwY;
        public int dwXSize;
        public int dwYSize;
        public int dwXCountChars;
        public int dwYCountChars;
        public int dwFillAttribute;
        public int dwFlags;
        public short wShowWindow;
        public short cbReserved2;
        public Pointer lpReserved2;
        public Pointer hStdInput;
        public Pointer hStdOutput;
        public Pointer hStdError;
    }

    /** Win32 {@code STARTUPINFOEXW} structure. */
    @Structure.FieldOrder({"startupInfo", "lpAttributeList"})
    public static class StartupInfoExW extends Structure {

        public StartupInfoW startupInfo = new StartupInfoW();
        public Pointer lpAttributeList;
    }

    /** Win32 {@code PROCESS_INFORMATION} structure. */
    @Structure.FieldOrder({"hProcess", "hThread", "dwProcessId", "dwThreadId"})
    public static class ProcessInformation extends Structure {

        public Pointer hProcess;
        public Pointer hThread;
        public int dwProcessId;
        public int dwThreadId;
    }

    /** Pointer-sized unsigned Win32 integer type ({@code SIZE_T} / {@code DWORD_PTR}). */
    public static final class SizeT extends IntegerType {

        private static final long serialVersionUID = 1L;

        public SizeT() {
            this(0L);
        }

        public SizeT(long value) {
            super(Native.POINTER_SIZE, value, true);
        }
    }

    /** Whether this host uses Windows ACL semantics without POSIX permissions. */
    static boolean isSupported() {
        return FileKind.of(FileSystems.getDefault()) == FileKind.ACL;
    }

    /**
     * Spawns {@code command} with inherited handles strictly restricted to {@code NUL} (stdin) and {@code logFile}
     * (stdout and stderr).
     */
    static ResidentLauncher.StartedResident spawn(List<String> command, Path workingDirectory, Path logFile)
            throws IOException {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Objects.requireNonNull(logFile, "logFile");
        String commandLine = formatCommandLine(command);
        return spawnFormatted(Functions.KERNEL32, commandLine, workingDirectory, logFile);
    }

    /**
     * Waits up to {@code waitMillis} until the process with this pid, which is seen ended, has let go of all it held, and says
     * whether it has. Windows sets the exit code of a process, which {@link ProcessHandle#isAlive} reads, before the process
     * closes its handles: a file that it held open (the copy of the jar of a resident program) stays held a moment longer, until
     * the process object is signalled, and {@link ProcessHandle#of} no longer finds the process meanwhile. Only the process
     * object tells, so it is opened by its pid. A pid that names no process object counts as let go, and so does one that names a
     * live process: that is a later process with the same number, the one asked about has gone in full.
     */
    static boolean awaitReleased(long pid, long waitMillis) {
        return awaitReleased(Functions.KERNEL32, pid, waitMillis);
    }

    /** {@link #awaitReleased(long, long)} with the {@link Kernel32} given (a fake in the unit tests). */
    static boolean awaitReleased(Kernel32 kernel, long pid, long waitMillis) {
        Pointer process = kernel.OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, 0, (int) pid);
        if (process == null || Pointer.nativeValue(process) == 0L) {
            return true;
        }
        try {
            IntByReference code = new IntByReference();
            if (kernel.GetExitCodeProcess(process, code) != 0 && code.getValue() == STILL_ACTIVE) {
                return true;
            }
            return kernel.WaitForSingleObject(process, Math.clamp(waitMillis, 0, Integer.MAX_VALUE)) == WAIT_OBJECT_0;
        } finally {
            kernel.CloseHandle(process);
        }
    }

    /** Package-private seam allowing deterministic unit tests with a fake {@link Kernel32} implementation. */
    static StartedProcess spawn(Kernel32 kernel, List<String> command, Path workingDirectory, Path logFile)
            throws IOException {
        Objects.requireNonNull(kernel, "kernel");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Objects.requireNonNull(logFile, "logFile");
        return spawnFormatted(kernel, formatCommandLine(command), workingDirectory, logFile);
    }

    private static StartedProcess spawnFormatted(Kernel32 kernel, String commandLine, Path workingDirectory,
            Path logFile) throws IOException {
        String workDirText = workingDirectory.toAbsolutePath().normalize().toString();
        String logFileText = logFile.toAbsolutePath().normalize().toString();

        Pointer hProcess = Pointer.NULL;
        try {
            try (SpawnResources resources = new SpawnResources(kernel)) {
                SecurityAttributes sa = new SecurityAttributes();
                sa.nLength = sa.size();
                sa.bInheritHandle = 1;

                Pointer hNul = openFile(kernel, "NUL", GENERIC_READ, OPEN_EXISTING, sa);
                resources.setNul(hNul);

                Pointer hLog = openFile(kernel, logFileText, FILE_APPEND_DATA | SYNCHRONIZE, OPEN_ALWAYS, sa);
                resources.setLog(hLog);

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
                resources.setAttrList(attrList);

                // Deduplicated handle list: UpdateProcThreadAttribute rejects duplicate entries with ERROR_INVALID_PARAMETER.
                // Keep the buffer strongly reachable in SpawnResources until DeleteProcThreadAttributeList runs.
                Memory handles = new Memory(2L * Native.POINTER_SIZE);
                handles.setPointer(0, hNul);
                handles.setPointer(Native.POINTER_SIZE, hLog);
                resources.setHandles(handles);
                if (kernel.UpdateProcThreadAttribute(
                        attrList, 0, new SizeT(PROC_THREAD_ATTRIBUTE_HANDLE_LIST), handles,
                        new SizeT(handles.size()), Pointer.NULL, Pointer.NULL) == 0) {
                    throw failure("UpdateProcThreadAttribute", Native.getLastError());
                }

                StartupInfoExW startupInfoEx = new StartupInfoExW();
                startupInfoEx.startupInfo.cb = startupInfoEx.size();
                startupInfoEx.startupInfo.dwFlags = STARTF_USESTDHANDLES;
                startupInfoEx.startupInfo.hStdInput = hNul;
                startupInfoEx.startupInfo.hStdOutput = hLog;
                startupInfoEx.startupInfo.hStdError = hLog;
                startupInfoEx.lpAttributeList = attrList;

                Memory commandBuffer = toWideStringMemory(commandLine);
                Memory workDirBuffer = toWideStringMemory(workDirText);
                ProcessInformation processInfo = new ProcessInformation();
                if (kernel.CreateProcessW(
                        Pointer.NULL, commandBuffer, Pointer.NULL, Pointer.NULL, 1,
                        EXTENDED_STARTUPINFO_PRESENT | CREATE_NO_WINDOW, Pointer.NULL,
                        workDirBuffer, startupInfoEx, processInfo) == 0) {
                    throw failure("CreateProcessW", Native.getLastError());
                }

                hProcess = processInfo.hProcess;
                closeHandleChecked(kernel, processInfo.hThread);
            }
            return new StartedProcess(kernel, hProcess);
        } catch (IOException failure) {
            closeHandleBestEffort(kernel, hProcess, failure);
            throw failure;
        } catch (RuntimeException failure) {
            closeHandleBestEffort(kernel, hProcess, failure);
            throw failure;
        }
    }

    /** Formats {@code command} according to Windows CRT {@code CommandLineToArgvW} escaping rules. */
    static String formatCommandLine(List<String> command) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("command must not be empty");
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < command.size(); i++) {
            String arg = command.get(i);
            if (arg == null) {
                throw new IllegalArgumentException("command argument must not be null");
            }
            if (arg.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("command argument must not contain NUL characters");
            }
            if (i > 0) {
                out.append(' ');
            }
            appendQuotedArgument(out, arg);
        }
        return out.toString();
    }

    private static void appendQuotedArgument(StringBuilder out, String arg) {
        if (!needsQuoting(arg)) {
            out.append(arg);
            return;
        }
        out.append('"');
        int backslashes = 0;
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\\') {
                backslashes++;
            } else if (c == '"') {
                appendBackslashes(out, backslashes * 2 + 1);
                out.append('"');
                backslashes = 0;
            } else {
                appendBackslashes(out, backslashes);
                out.append(c);
                backslashes = 0;
            }
        }
        appendBackslashes(out, backslashes * 2);
        out.append('"');
    }

    private static boolean needsQuoting(String arg) {
        if (arg.isEmpty()) {
            return true;
        }
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == ' ' || c == '\t' || c == '"') {
                return true;
            }
        }
        return false;
    }

    private static void appendBackslashes(StringBuilder out, int count) {
        for (int i = 0; i < count; i++) {
            out.append('\\');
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
        if (isInvalidHandle(handle)) {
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

    private static void closeHandleChecked(Kernel32 kernel, Pointer handle) throws IOException {
        if (Pointer.nativeValue(handle) == 0L) {
            return;
        }
        if (kernel.CloseHandle(handle) == 0) {
            throw failure("CloseHandle", Native.getLastError());
        }
    }

    private static void closeHandleBestEffort(Kernel32 kernel, Pointer handle, Throwable primary) {
        if (Pointer.nativeValue(handle) == 0L) {
            return;
        }
        try {
            closeHandleChecked(kernel, handle);
        } catch (IOException | RuntimeException suppressed) {
            primary.addSuppressed(suppressed);
        }
    }

    private static IOException failure(String operation, int lastError) {
        return new IOException(operation + " failed with error " + lastError);
    }

    private static final class SpawnResources implements AutoCloseable {

        private final Kernel32 kernel;
        private Pointer hNul = Pointer.NULL;
        private Pointer hLog = Pointer.NULL;
        private Memory attrList;
        private Memory handles;

        SpawnResources(Kernel32 kernel) {
            this.kernel = kernel;
        }

        void setNul(Pointer handle) {
            this.hNul = handle;
        }

        void setLog(Pointer handle) {
            this.hLog = handle;
        }

        void setAttrList(Memory segment) {
            this.attrList = segment;
        }

        void setHandles(Memory handles) {
            this.handles = handles;
        }

        @Override
        public void close() throws IOException {
            Throwable failure = null;
            if (attrList != null) {
                try {
                    kernel.DeleteProcThreadAttributeList(attrList);
                } catch (RuntimeException ex) {
                    failure = record(failure, ex);
                }
            }
            handles = null;
            attrList = null;
            failure = closeOne(kernel, hLog, failure);
            failure = closeOne(kernel, hNul, failure);
            if (failure != null) {
                if (failure instanceof IOException io) {
                    throw io;
                }
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IOException("failed releasing Windows spawn resources", failure);
            }
        }

        private static Throwable closeOne(Kernel32 kernel, Pointer handle, Throwable failure) {
            try {
                closeHandleChecked(kernel, handle);
            } catch (IOException | RuntimeException ex) {
                return record(failure, ex);
            }
            return failure;
        }

        private static Throwable record(Throwable first, Throwable next) {
            if (first == null) {
                return next;
            }
            first.addSuppressed(next);
            return first;
        }
    }

    static final class StartedProcess implements ResidentLauncher.StartedResident {

        private final Kernel32 kernel;
        private final Pointer processHandle;
        private final AtomicBoolean closed = new AtomicBoolean();

        StartedProcess(Kernel32 kernel, Pointer processHandle) {
            this.kernel = kernel;
            this.processHandle = processHandle;
        }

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

    /**
     * Lazy native lookup holder so non-ACL hosts never load {@code kernel32}. The Win32 call cannot be avoided:
     * {@code ProcessBuilder} of JDK 25 calls {@code CreateProcessW} with {@code bInheritHandles} TRUE and no handle list,
     * so the child inherits every inheritable handle of the caller, including the pipes of an enclosing caller; only
     * {@code PROC_THREAD_ATTRIBUTE_HANDLE_LIST} limits the inheritance, and the JDK offers no way to set it.
     */
    private static final class Functions {

        static final Kernel32 KERNEL32 = Native.load("kernel32", Kernel32.class);

        private Functions() {}
    }

    /** JNA {@code kernel32} mapping using the Win32 {@code __stdcall} calling convention. */
    interface Kernel32 extends StdCallLibrary {

        Pointer CreateFileW(
                Pointer lpFileName,
                int dwDesiredAccess,
                int dwShareMode,
                SecurityAttributes lpSecurityAttributes,
                int dwCreationDisposition,
                int dwFlagsAndAttributes,
                Pointer hTemplateFile);

        int InitializeProcThreadAttributeList(
                Pointer lpAttributeList,
                int dwAttributeCount,
                int dwFlags,
                Pointer lpSize);

        int UpdateProcThreadAttribute(
                Pointer lpAttributeList,
                int dwFlags,
                SizeT attribute,
                Pointer lpValue,
                SizeT cbSize,
                Pointer lpPreviousValue,
                Pointer lpReturnSize);

        void DeleteProcThreadAttributeList(Pointer lpAttributeList);

        int CreateProcessW(
                Pointer lpApplicationName,
                Pointer lpCommandLine,
                Pointer lpProcessAttributes,
                Pointer lpThreadAttributes,
                int bInheritHandles,
                int dwCreationFlags,
                Pointer lpEnvironment,
                Pointer lpCurrentDirectory,
                StartupInfoExW lpStartupInfo,
                ProcessInformation lpProcessInformation);

        int WaitForSingleObject(Pointer hHandle, int dwMilliseconds);

        Pointer OpenProcess(int dwDesiredAccess, int bInheritHandle, int dwProcessId);

        int GetExitCodeProcess(Pointer hProcess, IntByReference lpExitCode);

        int CloseHandle(Pointer hObject);
    }
}
