// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * Package-private Win32 {@code kernel32} boundary for {@link PinnedDirectory}, reached only from
 * {@link PinnedDirectory#open(Path)} when {@link java.nio.file.SecureDirectoryStream} is unavailable.
 *
 * <p>Opens the directory handle with {@code FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT} and omits
 * {@code FILE_SHARE_DELETE} so the kernel prevents renaming or deleting the pinned directory while open. The folders above it
 * are opened one by one from the root, and the final path the kernel reports for each must lie directly below the one before,
 * so a handle that was led to another place is refused. Every child path is derived from the canonical
 * {@code GetFinalPathNameByHandleW} prefix and every child handle is opened with {@code FILE_FLAG_OPEN_REPARSE_POINT}. A file
 * that has a second name (a hard link) is refused by its open handle.
 *
 * <p>Renames and deletions execute via {@code SetFileInformationByHandle} on the very handle that was checked, never by the
 * path of the source. A rename acts on the directory entry of its target: it never follows it, and the kernel refuses to put a
 * file over a directory.
 *
 * <p>Every path is given to the kernel in its extended-length form ({@code \\?\}), so a path of 260 characters or more is
 * opened as {@link PathGuards} read it.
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
    static final int FILE_FLAG_WRITE_THROUGH = 0x80000000;

    static final int FILE_NAME_NORMALIZED = 0x0;

    /** Members of {@code FILE_INFO_BY_HANDLE_CLASS}. */
    static final int FILE_RENAME_INFO = 3;
    static final int FILE_DISPOSITION_INFO = 4;
    static final int FILE_RENAME_INFO_EX = 22;

    static final int FILE_RENAME_FLAG_REPLACE_IF_EXISTS = 0x00000001;
    static final int FILE_RENAME_FLAG_POSIX_SEMANTICS = 0x00000002;

    static final int ERROR_INVALID_FUNCTION = 1;
    static final int ERROR_FILE_NOT_FOUND = 2;
    static final int ERROR_PATH_NOT_FOUND = 3;
    static final int ERROR_NO_MORE_FILES = 18;
    static final int ERROR_NOT_SUPPORTED = 50;
    static final int ERROR_FILE_EXISTS = 80;
    static final int ERROR_INVALID_PARAMETER = 87;
    static final int ERROR_ALREADY_EXISTS = 183;

    /**
     * The layout of {@code FILE_RENAME_INFO}: a {@code DWORD} of flags, a {@code HANDLE} (aligned to its own size), a
     * {@code DWORD} with the length of the name in bytes, and the name in UTF-16.
     */
    static final int RENAME_ROOT_OFFSET = Native.POINTER_SIZE;
    static final int RENAME_LENGTH_OFFSET = RENAME_ROOT_OFFSET + Native.POINTER_SIZE;
    static final int RENAME_NAME_OFFSET = RENAME_LENGTH_OFFSET + Integer.BYTES;

    private static final String EXTENDED = "\\\\?\\";
    private static final String EXTENDED_UNC = "\\\\?\\UNC\\";
    private static final String UNC = "\\\\";

    private static final int SHARE_ALL = FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE;
    /** Opens the entry itself, a directory as well as a file, and never what a reparse point names. */
    private static final int THE_ENTRY_ITSELF = FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT;

    private static final int INITIAL_PATH_CHARS = 512;
    private static final int MAX_PATH_CHARS = 65536;
    private static final int READ_BUFFER_BYTES = 8192;
    private static final int WRITE_CHUNK_BYTES = 65536;
    private static final int RENAME_ATTEMPTS = 3;
    private static final Set<OpenOption> CREATE_TO_WRITE =
            Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);

    private final Kernel32 kernel;
    private final Path path;
    /** {@link #path} as the kernel is asked for it. */
    private final String openPath;
    private final OpenHandle handle;
    private final String finalPath;
    private final FileIdentity identity;
    private final boolean checkHostPathGuards;
    private final AtomicBoolean closed = new AtomicBoolean();

    private WindowsPinnedDirectory(Kernel32 kernel, Path path, String openPath, OpenHandle handle, String finalPath,
            FileIdentity identity, boolean checkHostPathGuards) {
        this.kernel = kernel;
        this.path = path;
        this.openPath = openPath;
        this.handle = handle;
        this.finalPath = finalPath;
        this.identity = identity;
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
        return open(kernel, directory, true);
    }

    /** Package-private seam allowing deterministic unit tests with a fake {@link Kernel32} implementation. */
    static WindowsPinnedDirectory open(Kernel32 kernel, Path directory) throws IOException {
        return open(kernel, directory, false);
    }

    private static WindowsPinnedDirectory open(Kernel32 kernel, Path directory, boolean checkHostPathGuards)
            throws IOException {
        String target = extendedPath(directory);
        return pin(kernel, directory, target, finalPathAbove(kernel, target), checkHostPathGuards);
    }

    /**
     * Opens {@code target} and keeps its handle, once the handle is known to be the plain directory that {@code logicalPath}
     * names: its final path lies directly below {@code above}, and opening the path again gives the same directory.
     */
    private static WindowsPinnedDirectory pin(Kernel32 kernel, Path logicalPath, String target, @Nullable String above,
            boolean checkHostPathGuards) throws IOException {
        try (OpenHandle opened = openHandle(kernel, target, FILE_LIST_DIRECTORY | FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE, OPEN_EXISTING, THE_ENTRY_ITSELF)) {
            ByHandleFileInformation info = opened.info();
            requirePlainDirectory(info, target);
            String canonical = requireDirectlyBelow(above, opened.finalPath(), target);
            FileIdentity identity = FileIdentity.of(info);
            String openPath = extendedPath(logicalPath);
            requireSameDirectory(kernel, openPath, canonical, identity);
            return new WindowsPinnedDirectory(kernel, logicalPath, openPath, opened.transfer(), canonical, identity,
                    checkHostPathGuards);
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
        return pin(kernel, path.resolve(name), childPath(name), finalPath, checkHostPathGuards);
    }

    @Override
    public void copyTo(String name, long maxBytes, OutputStream out) throws IOException {
        PinnedDirectory.requireChildName(name);
        Objects.requireNonNull(out, "out");
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must not be negative");
        }
        ensureOpen();
        verifyUnchanged();
        String target = childPath(name);
        try (OpenHandle file = requirePresent(openIfPresent(kernel, target, GENERIC_READ, FILE_SHARE_READ), name)) {
            ByHandleFileInformation info = file.info();
            requirePlainFile(info, target);
            if (size(info) > maxBytes) {
                throw new FileSystemException(target, null, "larger than " + maxBytes + " bytes");
            }
            copyBounded(file, maxBytes, out);
        }
    }

    @Override
    public void writeAtomic(String name, NewFile file, Content content) throws IOException {
        PinnedDirectory.requireChildName(name);
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(content, "content");
        ensureOpen();
        if (file.owner() != null || file.group() != null) {
            throw new FileSystemException(path.resolve(name).toString(), null, "the file system has no POSIX owner and group");
        }
        verifyUnchanged();
        String target = childPath(name);
        requireReplaceable(target, file.existing());
        String tempName = PinnedDirectory.newTemporaryName();
        String tempPath = childPath(tempName);
        NewFile.Protection protection = file.protection();
        // one handle writes the file, renames it or deletes it: no step finds the file by its path again
        try (OpenHandle temp = protection == null ? createFile(tempPath) : createProtected(tempName, protection);
                Unfinished unfinished = new Unfinished(temp)) {
            if (protection != null) {
                // the handle lets nobody rename, replace or delete the file, so its path leads to it and to nothing else
                protection.settle(path.resolve(tempName));
            }
            try (ContentOutput out = new ContentOutput((bytes, offset, length) -> writeAll(temp, bytes, offset, length))) {
                content.writeTo(out);
            }
            if (kernel.FlushFileBuffers(temp.pointer) == 0) {
                throw failure("FlushFileBuffers", Native.getLastError(), tempPath);
            }
            verifyUnchanged();
            requirePlainFile(temp.info(), tempPath);
            rename(temp, target, file.existing());
            unfinished.finish();
        }
    }

    private OpenHandle createFile(String target) throws IOException {
        return openHandle(kernel, target, GENERIC_WRITE | DELETE, FILE_SHARE_READ, CREATE_NEW,
                FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_WRITE_THROUGH);
    }

    /**
     * Creates the file {@code name} with the attributes of {@code protection}, which {@code java.nio} hands to the system with the
     * creation, and opens it for the rest of the write. What is opened has to be the file that was created: a byte written
     * through the first channel has to show in the size that the handle tells, and to go again with it.
     */
    private OpenHandle createProtected(String name, NewFile.Protection protection) throws IOException {
        String target = childPath(name);
        try (Created created = new Created(path.resolve(name));
                SeekableByteChannel channel = Files.newByteChannel(created.file, CREATE_TO_WRITE, protection.fileAttributes());
                OpenHandle opened = openHandle(kernel, target, GENERIC_WRITE | DELETE, FILE_SHARE_READ | FILE_SHARE_WRITE,
                        OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_WRITE_THROUGH)) {
            requireSize(opened, 0);
            channel.write(ByteBuffer.allocate(1));
            requireSize(opened, 1);
            channel.truncate(0);
            requireSize(opened, 0);
            created.handOver();
            return opened.transfer();
        }
    }

    private static void requireSize(OpenHandle file, long expected) throws IOException {
        if (size(file.info()) != expected) {
            throw new FileSystemException(file.target, null, "file changed while it was written");
        }
    }

    private static long size(ByHandleFileInformation info) {
        return ((long) info.nFileSizeHigh << 32) | Integer.toUnsignedLong(info.nFileSizeLow);
    }

    /** A new file that no handle deletes yet: deleted unless it was handed over to one. */
    private static final class Created implements AutoCloseable {

        private final Path file;
        private boolean handedOver;

        Created(Path file) {
            this.file = file;
        }

        void handOver() {
            handedOver = true;
        }

        @Override
        public void close() throws IOException {
            if (!handedOver) {
                Files.deleteIfExists(file);
            }
        }
    }

    @Override
    public void moveWithin(String sourceName, String targetName, NewFile.Existing existing) throws IOException {
        PinnedDirectory.requireChildName(sourceName);
        PinnedDirectory.requireChildName(targetName);
        Objects.requireNonNull(existing, "existing");
        ensureOpen();
        verifyUnchanged();
        String source = childPath(sourceName);
        try (OpenHandle file = requirePresent(openIfPresent(kernel, source, DELETE | FILE_READ_ATTRIBUTES, SHARE_ALL,
                THE_ENTRY_ITSELF | FILE_FLAG_WRITE_THROUGH), sourceName)) {
            requirePlainFile(file.info(), source);
            if (!Objects.equals(sourceName, targetName)) {
                rename(file, childPath(targetName), existing);
            }
        }
    }

    @Override
    public void deleteIfExists(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        String target = childPath(name);
        try (OpenHandle child = openIfPresent(kernel, target, DELETE | FILE_READ_ATTRIBUTES, SHARE_ALL)) {
            if (child == null) {
                return;
            }
            ByHandleFileInformation info = child.info();
            requireNotReparsePoint(info, target);
            if (!isDirectory(info)) {
                requireOnlyName(info, target);
            }
            child.markDeleted();
        }
    }

    @Override
    public boolean isRegularFile(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        String target = childPath(name);
        ByHandleFileInformation info = inspect(target);
        if (info == null || isReparsePoint(info) || isDirectory(info)) {
            return false;
        }
        requireOnlyName(info, target);
        return true;
    }

    @Override
    public boolean isDirectory(String name) throws IOException {
        PinnedDirectory.requireChildName(name);
        ensureOpen();
        verifyUnchanged();
        ByHandleFileInformation info = inspect(childPath(name));
        return info != null && !isReparsePoint(info) && isDirectory(info);
    }

    @Override
    public List<String> listNames() throws IOException {
        ensureOpen();
        verifyUnchanged();
        String pattern = childPath("*");
        Win32FindDataW findData = new Win32FindDataW();
        Pointer found;
        try (Memory widePattern = toWideStringMemory(pattern)) {
            found = kernel.FindFirstFileW(widePattern, findData);
        }
        if (found == null || isInvalidHandle(found)) {
            int error = Native.getLastError();
            if (error == ERROR_FILE_NOT_FOUND) {
                return List.of();
            }
            throw failure("FindFirstFileW", error, pattern);
        }
        List<String> names = new ArrayList<>();
        try (Search search = new Search(kernel, found, pattern)) {
            do {
                String name = Native.toString(findData.cFileName);
                if (!".".equals(name) && !"..".equals(name)) {
                    names.add(name);
                }
            } while (search.next(findData));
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
        ByHandleFileInformation held = handle.info();
        requirePlainDirectory(held, finalPath);
        requireSamePlace(finalPath, identity, handle.finalPath(), held, finalPath);
        requireSameDirectory(kernel, openPath, finalPath, identity);
    }

    @Override
    public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
            handle.close();
        }
    }

    private String childPath(String name) {
        return withSeparator(finalPath) + name;
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new ClosedDirectoryStreamException();
        }
    }

    // ------------------------------------------------------------------------------------------------ paths

    /** The normalized path of {@code directory} in the extended-length form, which the kernel takes at any length. */
    private static String extendedPath(Path directory) {
        String text = directory.normalize().toString();
        if (text.startsWith(EXTENDED)) {
            return text;
        }
        return text.startsWith(UNC) ? EXTENDED_UNC + text.substring(UNC.length()) : EXTENDED + text;
    }

    /** The folders above {@code target} (an extended-length path), from its root down. */
    private static List<String> foldersAbove(String target) {
        int root = rootLength(target);
        List<String> folders = new ArrayList<>();
        if (target.length() > root) {
            folders.add(target.substring(0, root));
            for (int end = target.indexOf('\\', root); end >= 0; end = target.indexOf('\\', end + 1)) {
                folders.add(target.substring(0, end));
            }
        }
        return folders;
    }

    /** The length of {@code \\?\C:\} or {@code \\?\UNC\server\share\} at the start of {@code target}. */
    private static int rootLength(String target) {
        int from = EXTENDED.length();
        if (target.startsWith(EXTENDED_UNC)) {
            int server = target.indexOf('\\', EXTENDED_UNC.length());
            from = server < 0 ? target.length() : server + 1;
        }
        int end = target.indexOf('\\', from);
        return end < 0 ? target.length() : end + 1;
    }

    private static String withSeparator(String folder) {
        return folder.endsWith("\\") ? folder : folder + "\\";
    }

    /**
     * The final path of the folder that holds {@code target}, or {@code null} for a root. Every folder from the root down is
     * opened as the entry it is, has to be a plain directory, and has to lie directly below the one before it.
     */
    private static @Nullable String finalPathAbove(Kernel32 kernel, String target) throws IOException {
        String above = null;
        for (String folder : foldersAbove(target)) {
            try (OpenHandle opened = openHandle(kernel, folder, FILE_READ_ATTRIBUTES, SHARE_ALL, OPEN_EXISTING,
                    THE_ENTRY_ITSELF)) {
                requirePlainDirectory(opened.info(), folder);
                above = requireDirectlyBelow(above, opened.finalPath(), folder);
            }
        }
        return above;
    }

    /**
     * Requires {@code actual}, the final path of the handle opened for {@code target}, to be the entry of that name directly
     * below {@code above}; a root ({@code above} is {@code null}) is where the kernel says it is, as a substituted drive is.
     * The name may differ in case, and a short name ({@code PROGRA~1}) is reported as the long one.
     */
    private static String requireDirectlyBelow(@Nullable String above, String actual, String target)
            throws FileSystemException {
        if (above == null) {
            return actual;
        }
        String prefix = withSeparator(above);
        String asked = target.substring(target.lastIndexOf('\\') + 1);
        String name = actual.startsWith(prefix) ? actual.substring(prefix.length()) : "";
        boolean sameName = name.equalsIgnoreCase(asked) || asked.indexOf('~') >= 0;
        if (name.isEmpty() || name.indexOf('\\') >= 0 || !sameName) {
            throw new FileSystemException(target, null, "the opened directory is not the one the path names");
        }
        return actual;
    }

    /** Opens {@code openPath} again and requires it to be the plain directory with this final path and identity. */
    private static void requireSameDirectory(Kernel32 kernel, String openPath, String finalPath, FileIdentity identity)
            throws IOException {
        try (OpenHandle probe = openHandle(kernel, openPath, FILE_READ_ATTRIBUTES, SHARE_ALL, OPEN_EXISTING,
                THE_ENTRY_ITSELF)) {
            ByHandleFileInformation info = probe.info();
            requirePlainDirectory(info, openPath);
            requireSamePlace(finalPath, identity, probe.finalPath(), info, openPath);
        }
    }

    private static void requireSamePlace(String finalPath, FileIdentity identity, String actualPath,
            ByHandleFileInformation actual, String target) throws FileSystemException {
        if (!Objects.equals(identity, FileIdentity.of(actual)) || !Objects.equals(finalPath, actualPath)) {
            throw new FileSystemException(target, null, "pinned directory changed on disk");
        }
    }

    // ------------------------------------------------------------------------------------------------ what a handle is

    private static boolean isReparsePoint(ByHandleFileInformation info) {
        return (info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0;
    }

    private static boolean isDirectory(ByHandleFileInformation info) {
        return (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0;
    }

    private static void requireNotReparsePoint(ByHandleFileInformation info, String target) throws FileSystemException {
        if (isReparsePoint(info)) {
            throw new FileSystemException(target, null, "symbolic link or reparse point");
        }
    }

    private static void requirePlainDirectory(ByHandleFileInformation info, String target) throws FileSystemException {
        requireNotReparsePoint(info, target);
        if (!isDirectory(info)) {
            throw new FileSystemException(target, null, "not a directory");
        }
    }

    private static void requirePlainFile(ByHandleFileInformation info, String target) throws FileSystemException {
        requireNotReparsePoint(info, target);
        if (isDirectory(info)) {
            throw new FileSystemException(target, null, "not a regular file");
        }
        requireOnlyName(info, target);
    }

    /** Requires the file to have no other name: through one, a file outside the directory would be read, moved or replaced. */
    private static void requireOnlyName(ByHandleFileInformation info, String target) throws FileSystemException {
        if (info.nNumberOfLinks > 1) {
            throw new FileSystemException(target, null, "hard link: the file has another name");
        }
    }

    private @Nullable ByHandleFileInformation inspect(String target) throws IOException {
        try (OpenHandle child = openIfPresent(kernel, target, FILE_READ_ATTRIBUTES, SHARE_ALL)) {
            return child == null ? null : child.info();
        }
    }

    /** Whether {@code target} exists; what exists has to be something that {@code allowed} lets a file replace. */
    private boolean requireReplaceable(String target, NewFile.Existing allowed) throws IOException {
        ByHandleFileInformation existing = inspect(target);
        if (existing == null) {
            return false;
        }
        switch (allowed) {
            case PLAIN_FILE -> requirePlainFile(existing, target);
            case ANY_FILE -> {
                if (isDirectory(existing)) {
                    throw new FileSystemException(target, null, "not a regular file");
                }
            }
            case NOTHING -> throw new FileAlreadyExistsException(target);
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------ content and rename

    private void copyBounded(OpenHandle file, long maxBytes, OutputStream out) throws IOException {
        byte[] chunk = new byte[READ_BUFFER_BYTES];
        long total = 0;
        try (Memory buffer = new Memory(READ_BUFFER_BYTES)) {
            IntByReference bytesRead = new IntByReference();
            while (true) {
                if (kernel.ReadFile(file.pointer, buffer, READ_BUFFER_BYTES, bytesRead, Pointer.NULL) == 0) {
                    throw failure("ReadFile", Native.getLastError(), file.target);
                }
                int count = bytesRead.getValue();
                if (count == 0) {
                    break;
                }
                if (count > maxBytes - total) {
                    throw new FileSystemException(file.target, null, "larger than " + maxBytes + " bytes");
                }
                buffer.read(0, chunk, 0, count);
                out.write(chunk, 0, count);
                total += count;
            }
        }
    }

    private void writeAll(OpenHandle file, byte[] content, int from, int length) throws IOException {
        if (length == 0) {
            return;
        }
        int bufferSize = Math.min(length, WRITE_CHUNK_BYTES);
        try (Memory buffer = new Memory(bufferSize)) {
            IntByReference bytesWritten = new IntByReference();
            int done = 0;
            while (done < length) {
                int toWrite = Math.min(length - done, bufferSize);
                buffer.write(0, content, from + done, toWrite);
                if (kernel.WriteFile(file.pointer, buffer, toWrite, bytesWritten, Pointer.NULL) == 0) {
                    throw failure("WriteFile", Native.getLastError(), file.target);
                }
                int written = bytesWritten.getValue();
                if (written <= 0 || written > toWrite) {
                    throw new IOException("WriteFile returned invalid byte count " + written + " for " + file.target);
                }
                done += written;
            }
        }
    }

    /**
     * Gives the open file the name {@code target}. The target is looked at right before: where nothing is there, the rename is
     * asked for without the right to replace, so an entry that takes the name in between is looked at as well and not replaced
     * unseen.
     */
    private void rename(OpenHandle source, String target, NewFile.Existing allowed) throws IOException {
        for (int attempt = 0; attempt < RENAME_ATTEMPTS; attempt++) {
            boolean replace = requireReplaceable(target, allowed);
            int error = rename(source, target, replace);
            if (error == 0) {
                return;
            }
            boolean nameTaken = error == ERROR_ALREADY_EXISTS || error == ERROR_FILE_EXISTS;
            if (replace || !nameTaken) {
                throw failure("SetFileInformationByHandle (rename)", error, target);
            }
        }
        throw new FileAlreadyExistsException(target);
    }

    /**
     * Renames by handle and returns the error of the system, 0 for none. POSIX semantics replace a target that a reader still
     * has open; a volume that does not know them (FAT, some network shares) is asked for the plain rename.
     */
    private int rename(OpenHandle source, String target, boolean replace) {
        int replaceFlag = replace ? FILE_RENAME_FLAG_REPLACE_IF_EXISTS : 0;
        int error = rename(source, target, FILE_RENAME_INFO_EX, replaceFlag | FILE_RENAME_FLAG_POSIX_SEMANTICS);
        return switch (error) {
            case ERROR_INVALID_FUNCTION, ERROR_NOT_SUPPORTED, ERROR_INVALID_PARAMETER ->
                    rename(source, target, FILE_RENAME_INFO, replaceFlag);
            default -> error;
        };
    }

    private int rename(OpenHandle source, String target, int informationClass, int flags) {
        byte[] name = target.getBytes(StandardCharsets.UTF_16LE);
        // the size of the structure, which holds one character, and the name: so the name ends with a NUL that its length does not count
        int size = Math.ceilDiv(RENAME_NAME_OFFSET + Character.BYTES, Native.POINTER_SIZE) * Native.POINTER_SIZE + name.length;
        try (Memory information = new Memory(size)) {
            information.clear();
            information.setInt(0, flags);
            information.setInt(RENAME_LENGTH_OFFSET, name.length);
            information.write(RENAME_NAME_OFFSET, name, 0, name.length);
            return kernel.SetFileInformationByHandle(source.pointer, informationClass, information, size) == 0
                    ? Native.getLastError() : 0;
        }
    }

    // ------------------------------------------------------------------------------------------------ handles

    /** The volume and the index of a file on it: the same for every handle of one file. */
    private record FileIdentity(int volumeSerial, int indexHigh, int indexLow) {

        static FileIdentity of(ByHandleFileInformation info) {
            return new FileIdentity(info.dwVolumeSerialNumber, info.nFileIndexHigh, info.nFileIndexLow);
        }
    }

    /**
     * An open kernel handle, closed by try-with-resources: a failure to close is thrown when the body succeeded, and is kept as
     * a suppressed exception of whatever the body threw.
     */
    private static final class OpenHandle implements AutoCloseable {

        private final Kernel32 kernel;
        private final Pointer pointer;
        private final String target;
        private boolean transferred;

        OpenHandle(Kernel32 kernel, Pointer pointer, String target) {
            this.kernel = kernel;
            this.pointer = pointer;
            this.target = target;
        }

        ByHandleFileInformation info() throws IOException {
            ByHandleFileInformation info = new ByHandleFileInformation();
            if (kernel.GetFileInformationByHandle(pointer, info) == 0) {
                throw failure("GetFileInformationByHandle", Native.getLastError(), target);
            }
            return info;
        }

        String finalPath() throws IOException {
            int capacity = INITIAL_PATH_CHARS;
            while (capacity <= MAX_PATH_CHARS) {
                char[] buffer = new char[capacity];
                int length = kernel.GetFinalPathNameByHandleW(pointer, buffer, capacity, FILE_NAME_NORMALIZED);
                if (length == 0) {
                    throw failure("GetFinalPathNameByHandleW", Native.getLastError(), target);
                }
                if (length < capacity) {
                    return String.valueOf(buffer, 0, length);
                }
                capacity = length + 1;
            }
            throw new IOException("GetFinalPathNameByHandleW exceeded maximum path length for " + target);
        }

        /** The file goes when its last handle is closed. */
        void markDeleted() throws IOException {
            try (Memory disposition = new Memory(1)) {
                disposition.setByte(0, (byte) 1);
                if (kernel.SetFileInformationByHandle(pointer, FILE_DISPOSITION_INFO, disposition, 1) == 0) {
                    throw failure("SetFileInformationByHandle (delete)", Native.getLastError(), target);
                }
            }
        }

        /** The same handle for an owner that outlives this one, which no longer closes it. */
        OpenHandle transfer() {
            transferred = true;
            return new OpenHandle(kernel, pointer, target);
        }

        @Override
        public void close() throws IOException {
            if (!transferred && kernel.CloseHandle(pointer) == 0) {
                throw failure("CloseHandle", Native.getLastError(), target);
            }
        }
    }

    /** The temporary file of a write: deleted by its own handle unless the write finished. */
    private static final class Unfinished implements AutoCloseable {

        private final OpenHandle temp;
        private boolean finished;

        Unfinished(OpenHandle temp) {
            this.temp = temp;
        }

        void finish() {
            finished = true;
        }

        @Override
        public void close() throws IOException {
            if (!finished) {
                temp.markDeleted();
            }
        }
    }

    /** An open directory search. */
    private record Search(Kernel32 kernel, Pointer pointer, String pattern) implements AutoCloseable {

        boolean next(Win32FindDataW findData) throws IOException {
            if (kernel.FindNextFileW(pointer, findData) != 0) {
                return true;
            }
            int error = Native.getLastError();
            if (error != ERROR_NO_MORE_FILES) {
                throw failure("FindNextFileW", error, pattern);
            }
            return false;
        }

        @Override
        public void close() throws IOException {
            if (kernel.FindClose(pointer) == 0) {
                throw failure("FindClose", Native.getLastError(), pattern);
            }
        }
    }

    private static OpenHandle requirePresent(@Nullable OpenHandle opened, String logicalName) throws NoSuchFileException {
        if (opened == null) {
            throw new NoSuchFileException(logicalName);
        }
        return opened;
    }

    private static @Nullable OpenHandle openIfPresent(Kernel32 kernel, String target, int access, int share)
            throws IOException {
        return openIfPresent(kernel, target, access, share, THE_ENTRY_ITSELF);
    }

    private static @Nullable OpenHandle openIfPresent(Kernel32 kernel, String target, int access, int share, int flags)
            throws IOException {
        return create(kernel, target, access, share, OPEN_EXISTING, flags);
    }

    private static OpenHandle openHandle(Kernel32 kernel, String target, int access, int share, int disposition, int flags)
            throws IOException {
        return requirePresent(create(kernel, target, access, share, disposition, flags), target);
    }

    /** {@code CreateFileW}: {@code null} when {@code target} or a folder above it is not there. */
    private static @Nullable OpenHandle create(Kernel32 kernel, String target, int access, int share, int disposition,
            int flags) throws IOException {
        try (Memory wideTarget = toWideStringMemory(target)) {
            Pointer opened = kernel.CreateFileW(wideTarget, access, share, Pointer.NULL, disposition, flags, Pointer.NULL);
            if (opened != null && !isInvalidHandle(opened)) {
                return new OpenHandle(kernel, opened, target);
            }
            int error = Native.getLastError();
            if (error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND) {
                return null;
            }
            throw failure("CreateFileW", error, target);
        }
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

    private static FileSystemException failure(String operation, int lastError, String target) {
        return new FileSystemException(target, null, operation + " failed with error " + lastError);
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
                Pointer lpFileInformation,
                int dwBufferSize);

        @Nullable Pointer FindFirstFileW(Pointer lpFileName, Win32FindDataW lpFindFileData);

        int FindNextFileW(Pointer hFindFile, Win32FindDataW lpFindFileData);

        int FindClose(Pointer hFindFile);

        int CloseHandle(Pointer hObject);
    }
}
