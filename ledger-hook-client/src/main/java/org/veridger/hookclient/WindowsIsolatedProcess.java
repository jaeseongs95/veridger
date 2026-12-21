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
import java.io.Serial;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * Starts the detached resident hook program on Windows with an explicit inheritable handle list
 * ({@code CreateProcessW} + {@code STARTUPINFOEXW} + {@code PROC_THREAD_ATTRIBUTE_HANDLE_LIST}) so it inherits only NUL
 * for standard input and the state folder log file for standard output/error, never extra pipe handles held by an
 * enclosing caller.
 *
 * <p>Package-private and reached only by {@link ResidentLauncher}; {@link #isSupported()} directly probes whether the
 * {@code kernel32} native boundary can be loaded rather than guessing from file-system views. Uses JNA core
 * ({@code StdCallLibrary}) to invoke Win32 {@code kernel32} functions without {@code jna-platform} or
 * {@code java.lang.foreign}.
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

    private WindowsIsolatedProcess() {}

    /** Win32 {@code SECURITY_ATTRIBUTES} structure. */
    @Structure.FieldOrder({"nLength", "lpSecurityDescriptor", "bInheritHandle"})
    public static class SecurityAttributes extends Structure {

        public int nLength;
        public @Nullable Pointer lpSecurityDescriptor;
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
        public @Nullable Pointer lpReserved;
        public @Nullable Pointer lpDesktop;
        public @Nullable Pointer lpTitle;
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
        public @Nullable Pointer lpReserved2;
        public @Nullable Pointer hStdInput;
        public @Nullable Pointer hStdOutput;
        public @Nullable Pointer hStdError;
    }

    /** Win32 {@code STARTUPINFOEXW} structure. */
    @Structure.FieldOrder({"startupInfo", "lpAttributeList"})
    public static class StartupInfoExW extends Structure {

        public StartupInfoW startupInfo = new StartupInfoW();
        public @Nullable Pointer lpAttributeList;
    }

    /** Win32 {@code PROCESS_INFORMATION} structure. */
    @Structure.FieldOrder({"hProcess", "hThread", "dwProcessId", "dwThreadId"})
    public static class ProcessInformation extends Structure {

        public @Nullable Pointer hProcess;
        public @Nullable Pointer hThread;
        public int dwProcessId;
        public int dwThreadId;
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
     * (stdout and stderr).
     */
    static ResidentLauncher.StartedResident spawn(List<String> command, Path workingDirectory, Path logFile)
            throws IOException {
        String commandLine = formatCommandLine(command);
        if (Functions.KERNEL32 == null) {
            throw new IOException("kernel32 native boundary is not available on this host");
        }
        return spawnFormatted(Functions.KERNEL32, commandLine, workingDirectory, logFile);
    }

    /** Package-private seam allowing deterministic unit tests with a fake {@link Kernel32} implementation. */
    static StartedProcess spawn(Kernel32 kernel, List<String> command, Path workingDirectory, Path logFile)
            throws IOException {
        return spawnFormatted(kernel, formatCommandLine(command), workingDirectory, logFile);
    }

    private static StartedProcess spawnFormatted(Kernel32 kernel, String commandLine, Path workingDirectory,
            Path logFile) throws IOException {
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
                sa.nLength = sa.size();
                sa.bInheritHandle = 1;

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

                process.hold(processInfo.hProcess);
                closeHandleChecked(kernel, processInfo.hThread);
            }
            Pointer hProcess = process.handOver();
            if (hProcess == null) {
                throw new IOException("CreateProcessW gave no handle of the process");
            }
            return new StartedProcess(kernel, hProcess);
        }
    }

    /** Formats {@code command} according to Windows CRT {@code CommandLineToArgvW} escaping rules. */
    static String formatCommandLine(List<String> command) {
        if (command.isEmpty()) {
            throw new IllegalArgumentException("command must not be empty");
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < command.size(); i++) {
            String arg = command.get(i);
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
        out.repeat("\\", count);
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
    private static final class OwnedHandle implements AutoCloseable {

        private final Kernel32 kernel;
        private @Nullable Pointer handle;

        OwnedHandle(Kernel32 kernel) {
            this.kernel = kernel;
        }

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
    private static final class AttributeList implements AutoCloseable {

        private final Kernel32 kernel;
        private @Nullable Memory list;
        private @Nullable Memory handles;

        AttributeList(Kernel32 kernel) {
            this.kernel = kernel;
        }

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
            try {
                if (initialized != null) {
                    try (initialized) {
                        kernel.DeleteProcThreadAttributeList(initialized);
                    }
                }
            } finally {
                if (kept != null) {
                    kept.close();
                }
            }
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
    private static final class Functions {

        static final @Nullable Kernel32 KERNEL32 = linkKernel32(new NativeKernel32());

        private Functions() {}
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
                @Nullable SecurityAttributes lpSecurityAttributes,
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
                StartupInfoExW lpStartupInfo,
                ProcessInformation lpProcessInformation);

        int WaitForSingleObject(Pointer hHandle, int dwMilliseconds);

        int GetExitCodeProcess(Pointer hProcess, IntByReference lpExitCode);

        int CloseHandle(Pointer hObject);
    }
}
