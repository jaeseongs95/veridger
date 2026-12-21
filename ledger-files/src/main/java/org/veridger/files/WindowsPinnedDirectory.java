// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * Package-private Win32 {@code kernel32} boundary for {@link PinnedDirectory}, reached only from
 * {@link PinnedDirectory#open(Path)} when {@link java.nio.file.SecureDirectoryStream} is unavailable.
 *
 * <p>Opens the directory handle with {@code FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT} and omits
 * {@code FILE_SHARE_DELETE} so the kernel prevents renaming or deleting the pinned directory while open. Every child
 * path is derived from the canonical {@code GetFinalPathNameByHandleW} prefix, every child handle is opened with
 * {@code FILE_FLAG_OPEN_REPARSE_POINT}, and deletions execute via {@code SetFileInformationByHandle(FileDispositionInfo)}
 * on the verified handle.
 */
final class WindowsPinnedDirectory implements PinnedDirectory {

    static final int GENERIC_READ = 0x80000000;
    static final int GENERIC_WRITE = 0x40000000;
    static final int DELETE = 0x00010000;
    static final int FILE_LIST_DIRECTORY = 0x00000001;
    static final int FILE_READ_ATTRIBUTES = 0x00000080;

    static final int FILE_SHARE_READ = 0x00000001;
    static final int FILE_SHARE_WRITE = 0x00000002;
    static final int FILE_SHARE_DELETE = 0x00000004;

    static final int CREATE_NEW = 1;
    static final int OPEN_EXISTING = 3;

    static final int FILE_ATTRIBUTE_DIRECTORY = 0x00000010;
    static final int FILE_ATTRIBUTE_NORMAL = 0x00000080;
    static final int FILE_ATTRIBUTE_REPARSE_POINT = 0x00000400;

    static final int FILE_FLAG_OPEN_REPARSE_POINT = 0x00200000;
    static final int FILE_FLAG_BACKUP_SEMANTICS = 0x02000000;

    static final int MOVEFILE_REPLACE_EXISTING = 0x00000001;
    static final int MOVEFILE_WRITE_THROUGH = 0x00000008;

    static final int FILE_NAME_NORMALIZED = 0x0;
    static final int FILE_DISPOSITION_INFO = 4;

    static final int ERROR_FILE_NOT_FOUND = 2;
    static final int ERROR_PATH_NOT_FOUND = 3;
    static final int ERROR_NO_MORE_FILES = 18;

    private static final int INITIAL_PATH_CHARS = 512;
    private static final int MAX_PATH_CHARS = 65536;
    private static final int READ_BUFFER_BYTES = 8192;
    private static final int WRITE_CHUNK_BYTES = 65536;
    private static final int MAX_BYTE_ARRAY_BYTES = Integer.MAX_VALUE - 8;

    private final Kernel32 kernel;
    private final Path path;
    private final Pointer handle;
    private final String finalPath;
    private final int volumeSerial;
    private final int fileIndexHigh;
    private final int fileIndexLow;
    private final boolean checkHostPathGuards;
    private final AtomicBoolean closed = new AtomicBoolean();

    private WindowsPinnedDirectory(Kernel32 kernel, Path path, Pointer handle, String finalPath,
            int volumeSerial, int fileIndexHigh, int fileIndexLow, boolean checkHostPathGuards) {
        this.kernel = kernel;
        this.path = path;
        this.handle = handle;
        this.finalPath = finalPath;
        this.volumeSerial = volumeSerial;
        this.fileIndexHigh = fileIndexHigh;
        this.fileIndexLow = fileIndexLow;
        this.checkHostPathGuards = checkHostPathGuards;
    }

    static boolean isSupported() {
        return Functions.KERNEL32 != null;
    }

    static WindowsPinnedDirectory open(Path directory) throws IOException {
        Kernel32 kernel = Functions.KERNEL32;
        if (kernel == null) {
            throw new UnsupportedOperationException("Win32 kernel32 native boundary is not available on this host");
        }
        return openWithKernel(kernel, directory, directory.toString(), true);
    }

    /** Package-private seam allowing deterministic unit tests with a fake {@link Kernel32} implementation. */
    static WindowsPinnedDirectory open(Kernel32 kernel, Path directory) throws IOException {
        return openWithKernel(kernel, directory, directory.toString(), false);
    }

    private static WindowsPinnedDirectory openWithKernel(Kernel32 kernel, Path logicalPath, String openTarget,
            boolean checkHostPathGuards) throws IOException {
        Pointer dirHandle = openHandle(kernel, openTarget,
                FILE_LIST_DIRECTORY | FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE,
                OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT);
        boolean owned = false;
        try {
            ByHandleFileInformation info = readInfo(kernel, dirHandle, openTarget);
            if (isReparsePoint(info.dwFileAttributes)) {
                throw new FileSystemException(logicalPath.toString(), null, "symbolic link or reparse point");
            }
            if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0) {
                throw new FileSystemException(logicalPath.toString(), null, "not a directory");
            }
            String canonical = readFinalPath(kernel, dirHandle, openTarget);
            owned = true;
            return new WindowsPinnedDirectory(kernel, logicalPath, dirHandle, canonical,
                    info.dwVolumeSerialNumber, info.nFileIndexHigh, info.nFileIndexLow, checkHostPathGuards);
        } finally {
            if (!owned) {
                closeHandleChecked(kernel, dirHandle);
            }
        }
    }

    @Override
    public Path path() {
        return path;
    }

    @Override
    public PinnedDirectory openDirectory(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        return openWithKernel(kernel, path.resolve(name), childPath(name), checkHostPathGuards);
    }

    @Override
    public byte[] readAllBytes(String name, long maxBytes) throws IOException {
        PinnedDirectory.requireChildName(name);
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must not be negative");
        }
        ensureOpen();
        verifyUnchanged();
        String target = childPath(name);
        Pointer fileHandle = openChildOrThrowMissing(target, name, GENERIC_READ, FILE_SHARE_READ);
        try {
            ByHandleFileInformation info = readInfo(kernel, fileHandle, target);
            if (isReparsePoint(info.dwFileAttributes)) {
                throw new FileSystemException(target, null, "symbolic link or reparse point");
            }
            if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
                throw new FileSystemException(target, null, "not a regular file");
            }
            long declaredSize = ((long) info.nFileSizeHigh << 32) | Integer.toUnsignedLong(info.nFileSizeLow);
            if (declaredSize > maxBytes || declaredSize > MAX_BYTE_ARRAY_BYTES) {
                throw new FileSystemException(target, null, "larger than " + maxBytes + " bytes");
            }
            return readBounded(fileHandle, target, maxBytes);
        } finally {
            closeHandleChecked(kernel, fileHandle);
        }
    }

    @Override
    public void writeAtomic(String name, byte[] content) throws IOException {
        PinnedDirectory.requireChildName(name);
        Objects.requireNonNull(content, "content");
        ensureOpen();
        verifyUnchanged();
        String target = childPath(name);
        requireReplaceableTarget(target, name);
        String tempName = ".pinned-" + UUID.randomUUID() + ".tmp";
        String tempPath = childPath(tempName);
        boolean moved = false;
        boolean deletePending = false;
        IOException primary = null;
        try {
            Pointer tempHandle = openHandle(kernel, tempPath,
                    GENERIC_WRITE | DELETE,
                    0,
                    CREATE_NEW,
                    FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT);
            boolean deleteOnClose = true;
            try {
                writeAll(tempHandle, tempPath, content);
                if (kernel.FlushFileBuffers(tempHandle) == 0) {
                    throw failure("FlushFileBuffers", Native.getLastError(), tempPath);
                }
                deleteOnClose = false;
            } finally {
                if (deleteOnClose) {
                    deletePending = markDeleteIfPlain(tempHandle);
                }
                closeHandleChecked(kernel, tempHandle);
            }
            verifyUnchanged();
            requireReplaceableTarget(target, name);
            moveFileReplace(tempPath, target);
            moved = true;
        } catch (IOException failure) {
            primary = failure;
            throw failure;
        } finally {
            if (!moved && !deletePending) {
                cleanupTempFile(tempPath, primary);
            }
        }
    }

    @Override
    public void moveWithin(String sourceName, String targetName) throws IOException {
        PinnedDirectory.requireChildName(sourceName);
        PinnedDirectory.requireChildName(targetName);
        ensureOpen();
        verifyUnchanged();
        String source = childPath(sourceName);
        ByHandleFileInformation sourceInfo = inspectChild(source);
        if (sourceInfo == null) {
            throw new NoSuchFileException(sourceName);
        }
        if (isReparsePoint(sourceInfo.dwFileAttributes)) {
            throw new FileSystemException(source, null, "symbolic link or reparse point");
        }
        if ((sourceInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
            throw new FileSystemException(source, null, "not a regular file");
        }
        if (Objects.equals(sourceName, targetName)) {
            return;
        }
        String target = childPath(targetName);
        requireReplaceableTarget(target, targetName);
        moveFileReplace(source, target);
    }

    @Override
    public void deleteIfExists(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        String target = childPath(name);
        Pointer childHandle = openChildOrNull(target, DELETE | FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE);
        if (childHandle == null) {
            return;
        }
        try {
            ByHandleFileInformation info = readInfo(kernel, childHandle, target);
            if (isReparsePoint(info.dwFileAttributes)) {
                throw new FileSystemException(target, null, "symbolic link or reparse point");
            }
            FileDispositionInfo disposition = new FileDispositionInfo();
            disposition.deleteFile = 1;
            if (kernel.SetFileInformationByHandle(childHandle, FILE_DISPOSITION_INFO, disposition,
                    disposition.size()) == 0) {
                throw failure("SetFileInformationByHandle", Native.getLastError(), target);
            }
        } finally {
            closeHandleChecked(kernel, childHandle);
        }
    }

    @Override
    public boolean isRegularFile(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        ByHandleFileInformation info = inspectChild(childPath(name));
        return info != null && !isReparsePoint(info.dwFileAttributes)
                && (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
    }

    @Override
    public boolean isDirectory(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        ByHandleFileInformation info = inspectChild(childPath(name));
        return info != null && !isReparsePoint(info.dwFileAttributes)
                && (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0;
    }

    @Override
    public List<String> listNames() throws IOException {
        ensureOpen();
        verifyUnchanged();
        String pattern = finalPath.endsWith("\\") ? finalPath + "*" : finalPath + "\\*";
        Win32FindDataW findData = new Win32FindDataW();
        Pointer searchHandle;
        try (Memory widePattern = toWideStringMemory(pattern)) {
            searchHandle = kernel.FindFirstFileW(widePattern, findData);
        }
        if (searchHandle == null || isInvalidHandle(searchHandle)) {
            int error = Native.getLastError();
            if (error == ERROR_FILE_NOT_FOUND) {
                return List.of();
            }
            throw failure("FindFirstFileW", error, pattern);
        }
        List<String> names = new ArrayList<>();
        try {
            do {
                String name = Native.toString(findData.cFileName);
                if (!".".equals(name) && !"..".equals(name)) {
                    names.add(name);
                }
            } while (kernel.FindNextFileW(searchHandle, findData) != 0);
            int error = Native.getLastError();
            if (error != ERROR_NO_MORE_FILES) {
                throw failure("FindNextFileW", error, pattern);
            }
        } finally {
            kernel.FindClose(searchHandle);
        }
        Collections.sort(names);
        return List.copyOf(names);
    }

    @Override
    public void verifyUnchanged() throws IOException {
        ensureOpen();
        if (checkHostPathGuards) {
            PathGuards.requirePlainDirectories(path, true);
        }
        ByHandleFileInformation held = readInfo(kernel, handle, finalPath);
        if (isReparsePoint(held.dwFileAttributes) || (held.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0) {
            throw new FileSystemException(path.toString(), null, "pinned directory is no longer a plain directory");
        }
        String heldFinalPath = readFinalPath(kernel, handle, finalPath);
        if (!sameIdentity(held) || !Objects.equals(finalPath, heldFinalPath)) {
            throw new FileSystemException(path.toString(), null, "pinned directory changed on disk");
        }
        Pointer probe = openHandle(kernel, path.toString(),
                FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT);
        try {
            ByHandleFileInformation probeInfo = readInfo(kernel, probe, path.toString());
            if (isReparsePoint(probeInfo.dwFileAttributes)
                    || (probeInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0) {
                throw new FileSystemException(path.toString(), null, "pinned directory replaced by link or file");
            }
            String probeFinalPath = readFinalPath(kernel, probe, path.toString());
            if (!sameIdentity(probeInfo) || !Objects.equals(finalPath, probeFinalPath)) {
                throw new FileSystemException(path.toString(), null, "pinned directory changed on disk");
            }
        } finally {
            closeHandleChecked(kernel, probe);
        }
    }

    @Override
    public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
            closeHandleChecked(kernel, handle);
        }
    }

    private boolean sameIdentity(ByHandleFileInformation info) {
        return info.dwVolumeSerialNumber == volumeSerial
                && info.nFileIndexHigh == fileIndexHigh
                && info.nFileIndexLow == fileIndexLow;
    }

    private String childPath(String name) {
        return finalPath.endsWith("\\") ? finalPath + name : finalPath + "\\" + name;
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new ClosedDirectoryStreamException();
        }
    }

    private @Nullable ByHandleFileInformation inspectChild(String childPath) throws IOException {
        Pointer childHandle = openChildOrNull(childPath, FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE);
        if (childHandle == null) {
            return null;
        }
        try {
            return readInfo(kernel, childHandle, childPath);
        } finally {
            closeHandleChecked(kernel, childHandle);
        }
    }

    private void requireReplaceableTarget(String target, String name) throws IOException {
        ByHandleFileInformation existing = inspectChild(target);
        if (existing == null) {
            return;
        }
        if (isReparsePoint(existing.dwFileAttributes)) {
            throw new FileSystemException(target, null, "symbolic link or reparse point");
        }
        if ((existing.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
            throw new FileSystemException(name, null, "target is a directory");
        }
    }

    private Pointer openChildOrThrowMissing(String target, String logicalName, int access, int share)
            throws IOException {
        Pointer childHandle = openChildOrNull(target, access, share);
        if (childHandle == null) {
            throw new NoSuchFileException(logicalName);
        }
        return childHandle;
    }

    private @Nullable Pointer openChildOrNull(String target, int access, int share) throws IOException {
        try (Memory wideTarget = toWideStringMemory(target)) {
            Pointer opened = kernel.CreateFileW(
                    wideTarget, access, share, Pointer.NULL,
                    OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, Pointer.NULL);
            if (opened != null && !isInvalidHandle(opened)) {
                return opened;
            }
            int error = Native.getLastError();
            if (error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND) {
                return null;
            }
            throw failure("CreateFileW", error, target);
        }
    }

    private byte[] readBounded(Pointer fileHandle, String target, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[READ_BUFFER_BYTES];
        long total = 0;
        try (Memory buffer = new Memory(READ_BUFFER_BYTES)) {
            IntByReference bytesRead = new IntByReference();
            while (true) {
                if (kernel.ReadFile(fileHandle, buffer, READ_BUFFER_BYTES, bytesRead, Pointer.NULL) == 0) {
                    throw failure("ReadFile", Native.getLastError(), target);
                }
                int count = bytesRead.getValue();
                if (count == 0) {
                    break;
                }
                if (count > maxBytes - total || count > MAX_BYTE_ARRAY_BYTES - total) {
                    throw new FileSystemException(target, null, "larger than " + maxBytes + " bytes");
                }
                buffer.read(0, chunk, 0, count);
                out.write(chunk, 0, count);
                total += count;
            }
        }
        return out.toByteArray();
    }

    private void writeAll(Pointer fileHandle, String target, byte[] content) throws IOException {
        if (content.length == 0) {
            return;
        }
        int bufferSize = Math.min(content.length, WRITE_CHUNK_BYTES);
        try (Memory buffer = new Memory(bufferSize)) {
            IntByReference bytesWritten = new IntByReference();
            int offset = 0;
            while (offset < content.length) {
                int toWrite = Math.min(content.length - offset, bufferSize);
                buffer.write(0, content, offset, toWrite);
                if (kernel.WriteFile(fileHandle, buffer, toWrite, bytesWritten, Pointer.NULL) == 0) {
                    throw failure("WriteFile", Native.getLastError(), target);
                }
                int written = bytesWritten.getValue();
                if (written <= 0 || written > toWrite) {
                    throw new IOException("WriteFile returned invalid byte count " + written + " for " + target);
                }
                offset += written;
            }
        }
    }

    private void moveFileReplace(String source, String target) throws IOException {
        try (Memory wideSource = toWideStringMemory(source);
                Memory wideTarget = toWideStringMemory(target)) {
            if (kernel.MoveFileExW(wideSource, wideTarget, MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH) == 0) {
                throw failure("MoveFileExW", Native.getLastError(), target);
            }
        }
    }

    private boolean markDeleteIfPlain(Pointer fileHandle) {
        ByHandleFileInformation info = new ByHandleFileInformation();
        if (kernel.GetFileInformationByHandle(fileHandle, info) == 0 || isReparsePoint(info.dwFileAttributes)) {
            return false;
        }
        FileDispositionInfo disposition = new FileDispositionInfo();
        disposition.deleteFile = 1;
        return kernel.SetFileInformationByHandle(fileHandle, FILE_DISPOSITION_INFO, disposition, disposition.size()) != 0;
    }

    private void cleanupTempFile(String tempPath, @Nullable IOException primary) {
        try {
            Pointer tempHandle = openChildOrNull(tempPath, DELETE | FILE_READ_ATTRIBUTES,
                    FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE);
            if (tempHandle == null) {
                return;
            }
            try {
                ByHandleFileInformation info = readInfo(kernel, tempHandle, tempPath);
                if (!isReparsePoint(info.dwFileAttributes)
                        && (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0) {
                    FileDispositionInfo disposition = new FileDispositionInfo();
                    disposition.deleteFile = 1;
                    if (kernel.SetFileInformationByHandle(tempHandle, FILE_DISPOSITION_INFO, disposition,
                            disposition.size()) == 0 && primary != null) {
                        primary.addSuppressed(
                                failure("SetFileInformationByHandle", Native.getLastError(), tempPath));
                    }
                }
            } finally {
                closeHandleChecked(kernel, tempHandle);
            }
        } catch (IOException cleanupFailure) {
            if (primary != null) {
                primary.addSuppressed(cleanupFailure);
            }
        }
    }

    private static Pointer openHandle(Kernel32 kernel, String path, int access, int share, int disposition, int flags)
            throws IOException {
        try (Memory widePath = toWideStringMemory(path)) {
            Pointer opened = kernel.CreateFileW(
                    widePath, access, share, Pointer.NULL, disposition, flags, Pointer.NULL);
            if (opened == null || isInvalidHandle(opened)) {
                int error = Native.getLastError();
                if (error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND) {
                    throw new NoSuchFileException(path);
                }
                throw failure("CreateFileW", error, path);
            }
            return opened;
        }
    }

    private static ByHandleFileInformation readInfo(Kernel32 kernel, Pointer handle, String path) throws IOException {
        ByHandleFileInformation info = new ByHandleFileInformation();
        if (kernel.GetFileInformationByHandle(handle, info) == 0) {
            throw failure("GetFileInformationByHandle", Native.getLastError(), path);
        }
        return info;
    }

    private static String readFinalPath(Kernel32 kernel, Pointer handle, String path) throws IOException {
        int capacity = INITIAL_PATH_CHARS;
        while (capacity <= MAX_PATH_CHARS) {
            char[] buffer = new char[capacity];
            int length = kernel.GetFinalPathNameByHandleW(handle, buffer, capacity, FILE_NAME_NORMALIZED);
            if (length == 0) {
                throw failure("GetFinalPathNameByHandleW", Native.getLastError(), path);
            }
            if (length < capacity) {
                return String.valueOf(buffer, 0, length);
            }
            if (length >= MAX_PATH_CHARS) {
                throw new IOException("GetFinalPathNameByHandleW exceeded maximum path length for " + path);
            }
            capacity = length + 1;
        }
        throw new IOException("GetFinalPathNameByHandleW exceeded maximum path length for " + path);
    }

    private static boolean isReparsePoint(int attributes) {
        return (attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0;
    }

    private static Memory toWideStringMemory(String text) {
        Memory memory = new Memory((long) (text.length() + 1) * Native.WCHAR_SIZE);
        memory.setWideString(0, text);
        return memory;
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
            throw failure("CloseHandle", Native.getLastError(), "");
        }
    }

    private static IOException failure(String operation, int lastError, String target) {
        String suffix = target.isEmpty() ? "" : " for " + target;
        return new IOException(operation + " failed with error " + lastError + suffix);
    }

    /** Win32 {@code FILETIME} structure. */
    @Structure.FieldOrder({"dwLowDateTime", "dwHighDateTime"})
    public static class FileTime extends Structure {

        public int dwLowDateTime;
        public int dwHighDateTime;
    }

    /** Win32 {@code BY_HANDLE_FILE_INFORMATION} structure. */
    @Structure.FieldOrder({
            "dwFileAttributes",
            "ftCreationTime",
            "ftLastAccessTime",
            "ftLastWriteTime",
            "dwVolumeSerialNumber",
            "nFileSizeHigh",
            "nFileSizeLow",
            "nNumberOfLinks",
            "nFileIndexHigh",
            "nFileIndexLow"
    })
    public static class ByHandleFileInformation extends Structure {

        public int dwFileAttributes;
        public FileTime ftCreationTime = new FileTime();
        public FileTime ftLastAccessTime = new FileTime();
        public FileTime ftLastWriteTime = new FileTime();
        public int dwVolumeSerialNumber;
        public int nFileSizeHigh;
        public int nFileSizeLow;
        public int nNumberOfLinks;
        public int nFileIndexHigh;
        public int nFileIndexLow;
    }

    /** Win32 {@code WIN32_FIND_DATAW} structure. */
    @Structure.FieldOrder({
            "dwFileAttributes",
            "ftCreationTime",
            "ftLastAccessTime",
            "ftLastWriteTime",
            "nFileSizeHigh",
            "nFileSizeLow",
            "dwReserved0",
            "dwReserved1",
            "cFileName",
            "cAlternateFileName"
    })
    public static class Win32FindDataW extends Structure {

        public int dwFileAttributes;
        public FileTime ftCreationTime = new FileTime();
        public FileTime ftLastAccessTime = new FileTime();
        public FileTime ftLastWriteTime = new FileTime();
        public int nFileSizeHigh;
        public int nFileSizeLow;
        public int dwReserved0;
        public int dwReserved1;
        public char[] cFileName = new char[260];
        public char[] cAlternateFileName = new char[14];
    }

    /** Win32 {@code FILE_DISPOSITION_INFO} structure. */
    @Structure.FieldOrder({"deleteFile"})
    public static class FileDispositionInfo extends Structure {

        public byte deleteFile;
    }

    /** Seam allowing deterministic tests of a host without {@code kernel32}. */
    @FunctionalInterface
    interface Linker {
        Kernel32 link();
    }

    /** Returns {@code kernel32} when linkable, or {@code null} only on {@link UnsatisfiedLinkError}. */
    static @Nullable Kernel32 linkKernel32(Linker linker) {
        try {
            return linker.link();
        } catch (UnsatisfiedLinkError unavailable) {
            return null;
        }
    }

    private static final class Functions {

        static final @Nullable Kernel32 KERNEL32 = linkKernel32(() -> Native.load("kernel32", Kernel32.class));

        private Functions() {
        }
    }

    /** JNA {@code kernel32} mapping using the Win32 {@code __stdcall} calling convention. */
    interface Kernel32 extends StdCallLibrary {

        @Nullable Pointer CreateFileW(
                Pointer lpFileName,
                int dwDesiredAccess,
                int dwShareMode,
                @Nullable Pointer lpSecurityAttributes,
                int dwCreationDisposition,
                int dwFlagsAndAttributes,
                @Nullable Pointer hTemplateFile);

        int GetFileInformationByHandle(Pointer hFile, ByHandleFileInformation lpFileInformation);

        int GetFinalPathNameByHandleW(Pointer hFile, char[] lpszFilePath, int cchFilePath, int dwFlags);

        int ReadFile(
                Pointer hFile,
                Pointer lpBuffer,
                int nNumberOfBytesToRead,
                IntByReference lpNumberOfBytesRead,
                @Nullable Pointer lpOverlapped);

        int WriteFile(
                Pointer hFile,
                Pointer lpBuffer,
                int nNumberOfBytesToWrite,
                IntByReference lpNumberOfBytesWritten,
                @Nullable Pointer lpOverlapped);

        int FlushFileBuffers(Pointer hFile);

        int SetFileInformationByHandle(
                Pointer hFile,
                int fileInformationClass,
                FileDispositionInfo lpFileInformation,
                int dwBufferSize);

        int MoveFileExW(Pointer lpExistingFileName, Pointer lpNewFileName, int dwFlags);

        @Nullable Pointer FindFirstFileW(Pointer lpFileName, Win32FindDataW lpFindFileData);

        int FindNextFileW(Pointer hFindFile, Win32FindDataW lpFindFileData);

        int FindClose(Pointer hFindFile);

        int CloseHandle(Pointer hObject);
    }
}
