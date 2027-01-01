// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.ShortByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.DirectoryNotEmptyException;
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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Package-private Win32 {@code kernel32} boundary for {@link PinnedDirectory}, reached only from
 * {@link PinnedDirectory#open(Path)} when {@link java.nio.file.SecureDirectoryStream} is unavailable.
 *
 * <p>Opens the directory handle with {@code FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT} and omits
 * {@code FILE_SHARE_DELETE} so the kernel prevents renaming or deleting the pinned directory while open. The folders above it
 * are opened one by one from the root, and the final path the kernel reports for each must lie directly below the one before,
 * so a handle that was led to another place is refused; a drive has to be the drive that was asked for, or one that
 * {@code subst} made for the folder that is opened. Every child path is derived from the canonical
 * {@code GetFinalPathNameByHandleW} prefix and every child handle is opened with {@code FILE_FLAG_OPEN_REPARSE_POINT}. A file
 * that has a second name (a hard link) is refused by its open handle.
 *
 * <p>Renames and deletions execute via {@code SetFileInformationByHandle} on the very handle that was checked, never by the
 * path of the source. A rename acts on the directory entry of its target: it never follows it, and the kernel refuses to put a
 * file over a directory. The file that is replaced is looked at right before, but not held: the kernel replaces no file of
 * which a handle is open that forbids its deletion, not even a handle of this process. An entry that takes the place of the
 * checked file between the look and the rename is therefore replaced as well; what it leads to is never changed.
 *
 * <p>No sharing mode keeps a second name (a hard link) away from an open file. A new file is therefore checked before its first
 * byte and again before it gets its name, and one that is discarded is emptied first, so no other name of it keeps the content.
 *
 * <p>Every path is given to the kernel in its extended-length form ({@code \\?\}), so a path of 260 characters or more is
 * opened as {@link PathGuards} read it.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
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

    private static final int DACL_SECURITY_INFORMATION = 0x00000004;
    private static final int PROTECTED_DACL_SECURITY_INFORMATION = 0x80000000;
    private static final short SE_DACL_PROTECTED = 0x1000;

    /** Members of {@code FILE_INFO_BY_HANDLE_CLASS}. */
    static final int FILE_RENAME_INFO = 3;
    static final int FILE_DISPOSITION_INFO = 4;
    static final int FILE_END_OF_FILE_INFO = 6;
    static final int FILE_RENAME_INFO_EX = 22;

    static final int FILE_RENAME_FLAG_REPLACE_IF_EXISTS = 0x00000001;
    static final int FILE_RENAME_FLAG_POSIX_SEMANTICS = 0x00000002;

    static final int ERROR_INVALID_FUNCTION = 1;
    static final int ERROR_FILE_NOT_FOUND = 2;
    static final int ERROR_PATH_NOT_FOUND = 3;
    static final int ERROR_ACCESS_DENIED = 5;
    static final int ERROR_NO_MORE_FILES = 18;
    static final int ERROR_NOT_SUPPORTED = 50;
    static final int ERROR_FILE_EXISTS = 80;
    static final int ERROR_INVALID_PARAMETER = 87;
    static final int ERROR_DIR_NOT_EMPTY = 145;
    static final int ERROR_ALREADY_EXISTS = 183;

    /**
     * The layout of {@code FILE_RENAME_INFO}: a {@code DWORD} of flags, a {@code HANDLE} (aligned to its own size), a
     * {@code DWORD} with the length of the name in bytes, and the name in UTF-16.
     */
    static final int RENAME_ROOT_OFFSET = Native.POINTER_SIZE;
    static final int RENAME_LENGTH_OFFSET = RENAME_ROOT_OFFSET + Native.POINTER_SIZE;
    static final int RENAME_NAME_OFFSET = RENAME_LENGTH_OFFSET + Integer.BYTES;

    /**
     * The layout of {@code WIN32_FIND_DATAW}: eleven {@code DWORD}s (the attributes, three times, the size and two reserved ones),
     * the name in UTF-16 with a NUL behind it, and the short name.
     */
    private static final int FIND_NAME_OFFSET = 11 * Integer.BYTES;
    private static final int FIND_NAME_CHARS = 260;
    private static final int FIND_SHORT_NAME_OFFSET = FIND_NAME_OFFSET + FIND_NAME_CHARS * Character.BYTES;
    private static final int FIND_SHORT_NAME_CHARS = 14;
    private static final int FIND_DATA_BYTES = FIND_SHORT_NAME_OFFSET + FIND_SHORT_NAME_CHARS * Character.BYTES;

    private static final String EXTENDED = "\\\\?\\";
    private static final String EXTENDED_UNC = "\\\\?\\UNC\\";
    private static final String UNC = "\\\\";
    /** How the object manager names the folder of a substituted drive. */
    private static final String SUBSTITUTED = "\\??\\";

    private static final int SHARE_ALL = FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE;
    /** Opens the entry itself, a directory as well as a file, and never what a reparse point names. */
    private static final int THE_ENTRY_ITSELF = FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT;

    private static final int INITIAL_PATH_CHARS = 512;
    static final int MAX_PATH_CHARS = 65536;
    private static final int READ_BUFFER_BYTES = 8192;
    /** Every write of the handle of a new file waits for the disk, so the content is handed over in pieces of this size. */
    private static final int WRITE_CHUNK_BYTES = 256 * 1024;
    private static final int RENAME_ATTEMPTS = 3;
    private static final Set<OpenOption> CREATE_TO_WRITE =
            Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);

    private final Kernel32 kernel;
    @Getter
    private final Path path;
    /** {@link #path} as the kernel is asked for it. */
    private final String openPath;
    private final OpenHandle handle;
    private final String finalPath;
    private final FileIdentity identity;
    private final boolean checkHostPathGuards;
    private final AtomicBoolean closed = new AtomicBoolean();

    static boolean isSupported() {
        return Functions.KERNEL32 != null;
    }

    static WindowsPinnedDirectory open(Path directory) throws IOException {
        return open(kernel(), directory, true);
    }

    /** The identity of the entry {@code file}, of a link itself and not of what it names. */
    static Object fileKey(Path file) throws IOException {
        try (OpenHandle opened = openHandle(kernel(), extendedPath(file.toAbsolutePath()), FILE_READ_ATTRIBUTES, SHARE_ALL,
                OPEN_EXISTING, THE_ENTRY_ITSELF)) {
            return opened.info().identity();
        }
    }

    private static Kernel32 kernel() {
        Kernel32 kernel = Functions.KERNEL32;
        if (kernel == null) {
            throw new UnsupportedOperationException("Win32 kernel32 native boundary is not available on this host");
        }
        return kernel;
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
            String canonical = requireDirectlyBelow(kernel, above, opened.finalPath(), target);
            FileIdentity identity = info.identity();
            String openPath = extendedPath(logicalPath);
            requireSameDirectory(kernel, openPath, canonical, identity);
            return new WindowsPinnedDirectory(kernel, logicalPath, openPath, opened.transfer(), canonical, identity,
                    checkHostPathGuards);
        }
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
            if (info.size() > maxBytes) {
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
            requirePlainFile(temp.info(), tempPath);
            if (protection != null) {
                // the handle lets nobody rename, replace or delete the file, so its path leads to it and to nothing else
                protection.settle(path.resolve(tempName));
                requirePlainFile(temp.info(), tempPath);
            }
            GatheredWrites gathered = new GatheredWrites(temp);
            try (ContentOutput out = new ContentOutput(gathered::write)) {
                content.writeTo(out);
            }
            gathered.handOver();
            if (kernel.FlushFileBuffers(temp.pointer) == 0) {
                throw failure("FlushFileBuffers", Native.getLastError(), tempPath);
            }
            verifyUnchanged();
            requirePlainFile(temp.info(), tempPath);
            rename(temp, target, file.existing());
            unfinished.finish();
        }
    }

    /** Gathers the content of a new file into pieces; it takes as much memory as the content needs, up to one piece. */
    @RequiredArgsConstructor
    private final class GatheredWrites {

        private final OpenHandle file;
        private final ByteArrayOutputStream piece = new ByteArrayOutputStream(READ_BUFFER_BYTES);

        void write(byte[] bytes, int offset, int length) throws IOException {
            if (piece.size() + length > WRITE_CHUNK_BYTES) {
                handOver();
            }
            if (length > WRITE_CHUNK_BYTES) {
                writeAll(file, bytes, offset, length);
            } else {
                piece.write(bytes, offset, length);
            }
        }

        void handOver() throws IOException {
            piece.writeTo(new ContentOutput((bytes, offset, length) -> writeAll(file, bytes, offset, length)));
            piece.reset();
        }
    }

    /**
     * Creates a file with the rights that it inherits and lets others read it while it is written. A file that holds a secret is
     * written with a {@link NewFile.Protection} instead ({@link #createProtected}).
     */
    private OpenHandle createFile(String target) throws IOException {
        return openHandle(kernel, target, GENERIC_WRITE | DELETE, FILE_SHARE_READ, CREATE_NEW,
                FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_WRITE_THROUGH);
    }

    /**
     * Creates the file {@code name} with the attributes of {@code protection}, which {@code java.nio} hands to the system with the
     * creation, and opens it for the rest of the write. What is opened has to be the file that was created: a byte written
     * through the first channel has to show in the size that the handle tells, and to go again with it. The handle shares no read:
     * nobody can have the file open to read it from before its protection is settled. It shares the write with the first channel.
     */
    private OpenHandle createProtected(String name, NewFile.Protection protection) throws IOException {
        String target = childPath(name);
        try (Created created = new Created(name)) {
            try (SeekableByteChannel channel = Files.newByteChannel(path.resolve(name), CREATE_TO_WRITE,
                    protection.fileAttributes())) {
                OpenHandle opened = created.hold(openHandle(kernel, target, GENERIC_WRITE | DELETE, FILE_SHARE_WRITE,
                        OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_WRITE_THROUGH));
                requireSize(opened, 0);
                channel.write(ByteBuffer.allocate(1));
                requireSize(opened, 1);
                channel.truncate(0);
                requireSize(opened, 0);
            }
            return created.handOver();
        }
    }

    private static void requireSize(OpenHandle file, long expected) throws IOException {
        if (file.info().size() != expected) {
            throw new FileSystemException(file.target, null, "file changed while it was written");
        }
    }

    /** A new, still empty file and the handle that is to write it: closed and deleted unless the handle was handed over. */
    @RequiredArgsConstructor
    private final class Created implements AutoCloseable {

        private final String name;
        private @Nullable OpenHandle handle;
        private boolean handedOver;

        OpenHandle hold(OpenHandle opened) {
            handle = opened;
            return opened;
        }

        OpenHandle handOver() {
            OpenHandle opened = Objects.requireNonNull(handle, "handle");
            handedOver = true;
            return opened;
        }

        @Override
        public void close() throws IOException {
            if (handedOver) {
                return;
            }
            try (Closeable _ = () -> deleteIfExists(name)) {
                if (handle != null) {
                    handle.close();
                }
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
        try (OpenHandle file = requirePresent(openIfPresent(kernel, source, DELETE | FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE, THE_ENTRY_ITSELF | FILE_FLAG_WRITE_THROUGH), sourceName)) {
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
        List<String> names = new ArrayList<>();
        try (Memory findData = new Memory(FIND_DATA_BYTES); Search search = search(kernel, pattern, findData)) {
            if (search == null) {
                return List.of();
            }
            do {
                String name = foundText(findData, FIND_NAME_OFFSET, FIND_NAME_CHARS);
                if (!".".equals(name) && !"..".equals(name)) {
                    names.add(name);
                }
            } while (search.next(findData));
        }
        Collections.sort(names);
        return List.copyOf(names);
    }

    /** Starts a directory search, whose first entry is then in {@code findData}; {@code null} when nothing matches. */
    private static @Nullable Search search(Kernel32 kernel, String pattern, Memory findData) throws IOException {
        try (Memory widePattern = toWideStringMemory(pattern)) {
            Pointer found = kernel.FindFirstFileW(widePattern, findData);
            if (found != null && isValidHandle(found)) {
                return new Search(kernel, found, pattern);
            }
            int error = Native.getLastError();
            if (error == ERROR_FILE_NOT_FOUND) {
                return null;
            }
            throw failure("FindFirstFileW", error, pattern);
        }
    }

    /** A name that a directory search wrote into its {@code WIN32_FIND_DATAW}, up to the NUL. */
    private static String foundText(Memory findData, int offset, int chars) {
        char[] text = new char[chars];
        findData.getByteBuffer(offset, (long) chars * Character.BYTES).order(ByteOrder.LITTLE_ENDIAN).asCharBuffer().get(text);
        return Native.toString(text);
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

    // ------------------------------------------------------------------------------------------------ inheritance

    /**
     * Marks the ACL of {@code directory} as taking nothing from the folders above, and leaves its entries as they are.
     * {@code SetFileSecurityW} writes this one path only: {@code icacls} and the other ways of inheritance hand down anew to
     * everything below, which opens the closed folders there to the entries of their parents.
     */
    static void keepOutInherited(Path directory) throws IOException {
        String target = extendedPath(directory);
        WString name = new WString(target);
        Advapi32 advapi32 = Advapi32.INSTANCE;
        IntByReference length = new IntByReference();
        advapi32.GetFileSecurityW(name, DACL_SECURITY_INFORMATION, null, 0, length);
        try (Memory descriptor = new Memory(Math.max(1, length.getValue()))) {
            if (!advapi32.GetFileSecurityW(name, DACL_SECURITY_INFORMATION, descriptor, length.getValue(), length)
                    || !advapi32.SetSecurityDescriptorControl(descriptor, SE_DACL_PROTECTED, SE_DACL_PROTECTED)
                    || !advapi32.SetFileSecurityW(name, DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION,
                            descriptor)) {
                int error = Native.getLastError();
                if (error == ERROR_ACCESS_DENIED) {
                    throw new AccessDeniedException(directory.toString());
                }
                throw failure("protecting the ACL", error, target);
            }
        }
    }

    /** Whether the ACL of {@code directory} takes nothing from the folders above ({@code SE_DACL_PROTECTED}). */
    static boolean keepsOutInherited(Path directory) throws IOException {
        String target = extendedPath(directory);
        WString name = new WString(target);
        Advapi32 advapi32 = Advapi32.INSTANCE;
        IntByReference length = new IntByReference();
        advapi32.GetFileSecurityW(name, DACL_SECURITY_INFORMATION, null, 0, length);
        try (Memory descriptor = new Memory(Math.max(1, length.getValue()))) {
            ShortByReference control = new ShortByReference();
            if (!advapi32.GetFileSecurityW(name, DACL_SECURITY_INFORMATION, descriptor, length.getValue(), length)
                    || !advapi32.GetSecurityDescriptorControl(descriptor, control, new IntByReference())) {
                throw failure("GetFileSecurityW", Native.getLastError(), target);
            }
            return (control.getValue() & SE_DACL_PROTECTED) != 0;
        }
    }

    /** The {@code advapi32} functions of {@link #keepOutInherited} and {@link #keepsOutInherited}. */
    interface Advapi32 extends StdCallLibrary {

        Advapi32 INSTANCE = Native.load("advapi32", Advapi32.class);

        boolean GetFileSecurityW(WString path, int information, @Nullable Pointer descriptor, int length, IntByReference needed);

        boolean SetSecurityDescriptorControl(Pointer descriptor, short bitsOfInterest, short bitsToSet);

        boolean GetSecurityDescriptorControl(Pointer descriptor, ShortByReference control, IntByReference revision);

        boolean SetFileSecurityW(WString path, int information, Pointer descriptor);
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
                above = requireDirectlyBelow(kernel, above, opened.finalPath(), folder);
            }
        }
        return above;
    }

    /**
     * Requires {@code actual}, the final path of the handle opened for {@code target}, to be the entry of that name directly
     * below {@code above}; a root ({@code above} is {@code null}) has to be itself, or the folder of a substituted drive.
     * The name may differ in case, and a short name ({@code PROGRA~1}) is reported as the long one.
     */
    private static String requireDirectlyBelow(Kernel32 kernel, @Nullable String above, String actual, String target)
            throws IOException {
        boolean named;
        if (above == null) {
            named = sameFolder(actual, target) || isSubstituted(kernel, actual, target);
        } else {
            String prefix = withSeparator(above);
            String asked = target.substring(target.lastIndexOf('\\') + 1);
            String name = actual.startsWith(prefix) ? actual.substring(prefix.length()) : "";
            named = !name.isEmpty() && name.indexOf('\\') < 0
                    && (name.equalsIgnoreCase(asked) || hasShortName(kernel, actual, asked));
        }
        if (!named) {
            throw new FileSystemException(target, null, "the opened directory is not the one the path names");
        }
        return actual;
    }

    private static boolean sameFolder(String one, String other) {
        return withSeparator(one).equalsIgnoreCase(withSeparator(other));
    }

    /** Whether the root {@code target} is a drive that {@code subst} made for the folder {@code actual}. */
    private static boolean isSubstituted(Kernel32 kernel, String actual, String target) throws IOException {
        if (target.startsWith(EXTENDED_UNC)) {
            return false;
        }
        String drive = target.substring(EXTENDED.length(), target.length() - 1);
        char[] device = new char[MAX_PATH_CHARS];
        try (Memory wideDrive = toWideStringMemory(drive)) {
            if (kernel.QueryDosDeviceW(wideDrive, device, device.length) == 0) {
                throw failure("QueryDosDeviceW", Native.getLastError(), target);
            }
        }
        // the first name is the one in force; a real drive has the name of its device
        String name = Native.toString(device);
        return name.startsWith(SUBSTITUTED) && sameFolder(EXTENDED + name.substring(SUBSTITUTED.length()), actual);
    }

    /** Whether the file system gave {@code folder} the short name {@code asked}. */
    private static boolean hasShortName(Kernel32 kernel, String folder, String asked) throws IOException {
        try (Memory findData = new Memory(FIND_DATA_BYTES); Search search = search(kernel, folder, findData)) {
            return search != null
                    && foundText(findData, FIND_SHORT_NAME_OFFSET, FIND_SHORT_NAME_CHARS).equalsIgnoreCase(asked);
        }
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
        if (!Objects.equals(identity, actual.identity()) || !Objects.equals(finalPath, actualPath)) {
            throw new FileSystemException(target, null, "pinned directory changed on disk");
        }
    }

    // ------------------------------------------------------------------------------------------------ what a handle is

    private static boolean isReparsePoint(ByHandleFileInformation info) {
        return (info.attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0;
    }

    private static boolean isDirectory(ByHandleFileInformation info) {
        return (info.attributes() & FILE_ATTRIBUTE_DIRECTORY) != 0;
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

    /**
     * Requires the file to have exactly one name: through another one, a file outside the directory would be read, moved or
     * replaced, and a file without a name was deleted while it was opened.
     */
    private static void requireOnlyName(ByHandleFileInformation info, String target) throws FileSystemException {
        if (info.links() == 0) {
            throw new FileSystemException(target, null, "the file was deleted while it was opened");
        }
        if (info.links() != 1) {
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
    }

    /**
     * What the boundary asks of {@code BY_HANDLE_FILE_INFORMATION}. The structure is thirteen {@code DWORD}s: the attributes, three
     * times of two each, the volume serial number, the size (high, low), the number of links and the file index (high, low).
     */
    private record ByHandleFileInformation(int attributes, long size, int links, FileIdentity identity) {

        static final int BYTES = 13 * Integer.BYTES;
        private static final int VOLUME_SERIAL_OFFSET = 7 * Integer.BYTES;
        private static final int SIZE_HIGH_OFFSET = 8 * Integer.BYTES;
        private static final int SIZE_LOW_OFFSET = 9 * Integer.BYTES;
        private static final int LINKS_OFFSET = 10 * Integer.BYTES;
        private static final int INDEX_HIGH_OFFSET = 11 * Integer.BYTES;
        private static final int INDEX_LOW_OFFSET = 12 * Integer.BYTES;

        static ByHandleFileInformation read(Pointer structure) {
            long size = ((long) structure.getInt(SIZE_HIGH_OFFSET) << 32)
                    | Integer.toUnsignedLong(structure.getInt(SIZE_LOW_OFFSET));
            return new ByHandleFileInformation(structure.getInt(0), size, structure.getInt(LINKS_OFFSET),
                    new FileIdentity(structure.getInt(VOLUME_SERIAL_OFFSET), structure.getInt(INDEX_HIGH_OFFSET),
                            structure.getInt(INDEX_LOW_OFFSET)));
        }
    }

    /**
     * An open kernel handle, closed by try-with-resources: a failure to close is thrown when the body succeeded, and is kept as
     * a suppressed exception of whatever the body threw.
     */
    @RequiredArgsConstructor
    private static final class OpenHandle implements AutoCloseable {

        private final Kernel32 kernel;
        private final Pointer pointer;
        private final String target;
        private boolean transferred;

        ByHandleFileInformation info() throws IOException {
            try (Memory structure = new Memory(ByHandleFileInformation.BYTES)) {
                if (kernel.GetFileInformationByHandle(pointer, structure) == 0) {
                    throw failure("GetFileInformationByHandle", Native.getLastError(), target);
                }
                return ByHandleFileInformation.read(structure);
            }
        }

        String finalPath() throws IOException {
            int capacity = INITIAL_PATH_CHARS;
            while (true) {
                char[] buffer = new char[capacity];
                int length = kernel.GetFinalPathNameByHandleW(pointer, buffer, capacity, FILE_NAME_NORMALIZED);
                if (length == 0) {
                    throw failure("GetFinalPathNameByHandleW", Native.getLastError(), target);
                }
                // the answer is a DWORD: one above Integer.MAX_VALUE reads as a negative int and is no length of a path
                if (length < 0) {
                    throw new IOException("GetFinalPathNameByHandleW gave no length that a path can have for " + target);
                }
                if (length < capacity) {
                    return String.valueOf(buffer, 0, length);
                }
                // looked at before the arithmetic, which would overflow for the largest answers
                if (length >= MAX_PATH_CHARS) {
                    throw new IOException("GetFinalPathNameByHandleW exceeded maximum path length for " + target);
                }
                capacity = length + 1;
            }
        }

        /** Takes the content away, also from every other name of the file. */
        void empty() throws IOException {
            try (Memory endOfFile = new Memory(Long.BYTES)) {
                endOfFile.setLong(0, 0);
                if (kernel.SetFileInformationByHandle(pointer, FILE_END_OF_FILE_INFO, endOfFile, Long.BYTES) == 0) {
                    throw failure("SetFileInformationByHandle (empty)", Native.getLastError(), target);
                }
            }
        }

        /** The file goes when its last handle is closed. */
        void markDeleted() throws IOException {
            try (Memory disposition = new Memory(1)) {
                disposition.setByte(0, (byte) 1);
                if (kernel.SetFileInformationByHandle(pointer, FILE_DISPOSITION_INFO, disposition, 1) == 0) {
                    int error = Native.getLastError();
                    if (error == ERROR_DIR_NOT_EMPTY) {
                        throw new DirectoryNotEmptyException(target);
                    }
                    throw failure("SetFileInformationByHandle (delete)", error, target);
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

    /** The temporary file of a write: emptied and deleted by its own handle unless the write finished. */
    @RequiredArgsConstructor
    private static final class Unfinished implements AutoCloseable {

        private final OpenHandle temp;
        private boolean finished;

        void finish() {
            finished = true;
        }

        @Override
        public void close() throws IOException {
            if (!finished) {
                try (Closeable _ = temp::markDeleted) {
                    temp.empty();
                }
            }
        }
    }

    /** An open directory search. */
    private record Search(Kernel32 kernel, Pointer pointer, String pattern) implements AutoCloseable {

        boolean next(Memory findData) throws IOException {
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
            if (opened != null && isValidHandle(opened)) {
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

    private static boolean isValidHandle(Pointer handle) {
        long address = Pointer.nativeValue(handle);
        return address != 0L && address != -1L
                && (Native.POINTER_SIZE != Integer.BYTES || (int) address != -1);
    }

    private static FileSystemException failure(String operation, int lastError, String target) {
        return new FileSystemException(target, null, operation + " failed with error " + lastError);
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

    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Functions {

        static final @Nullable Kernel32 KERNEL32 = linkKernel32(() -> Native.load("kernel32", Kernel32.class));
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

        int GetFileInformationByHandle(Pointer hFile, Pointer lpFileInformation);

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

        @Nullable Pointer FindFirstFileW(Pointer lpFileName, Pointer lpFindFileData);

        int FindNextFileW(Pointer hFindFile, Pointer lpFindFileData);

        int FindClose(Pointer hFindFile);

        int QueryDosDeviceW(Pointer lpDeviceName, char[] lpTargetPath, int ucchMax);

        int CloseHandle(Pointer hObject);
    }
}
