// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jspecify.annotations.Nullable;

class PinnedDirectoryTest {

    @Test
    @DisplayName("open, writeAtomic, readAllBytes, moveWithin, openDirectory, listNames, deleteIfExists and idempotent close work")
    void lifecycleWorks(@TempDir Path temp) throws IOException {
        Path root = Files.createDirectory(temp.resolve("pinned"));
        PinnedDirectory closed;
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            closed = pinned;
            assertThat(pinned.path()).isEqualTo(root.toAbsolutePath());
            assertThat(pinned.listNames()).isEmpty();
            assertThat(pinned.isRegularFile("missing.txt")).isFalse();
            assertThat(pinned.isDirectory("missing-dir")).isFalse();

            byte[] first = "first-payload".getBytes(StandardCharsets.UTF_8);
            pinned.writeAtomic("data.txt", first);
            assertThat(pinned.isRegularFile("data.txt")).isTrue();
            assertThat(pinned.isDirectory("data.txt")).isFalse();
            assertThat(pinned.readAllBytes("data.txt", first.length)).isEqualTo(first);

            byte[] second = "replaced-payload".getBytes(StandardCharsets.UTF_8);
            pinned.writeAtomic("data.txt", second);
            assertThat(pinned.readAllBytes("data.txt", 1024)).isEqualTo(second);

            pinned.writeAtomic("empty.bin", new byte[0]);
            assertThat(pinned.readAllBytes("empty.bin", 0)).isEmpty();

            pinned.moveWithin("data.txt", "renamed.txt");
            assertThat(pinned.isRegularFile("data.txt")).isFalse();
            assertThat(pinned.isRegularFile("renamed.txt")).isTrue();
            assertThat(pinned.readAllBytes("renamed.txt", 1024)).isEqualTo(second);

            pinned.moveWithin("renamed.txt", "renamed.txt");
            assertThat(pinned.readAllBytes("renamed.txt", 1024)).isEqualTo(second);

            Path subPath = Files.createDirectory(root.resolve("sub"));
            try (PinnedDirectory sub = pinned.openDirectory("sub")) {
                assertThat(sub.path()).isEqualTo(subPath.toAbsolutePath());
                sub.writeAtomic("inner.txt", "ok".getBytes(StandardCharsets.UTF_8));
                assertThat(sub.readAllBytes("inner.txt", 16)).isEqualTo("ok".getBytes(StandardCharsets.UTF_8));
                sub.verifyUnchanged();
            }

            assertThat(pinned.isDirectory("sub")).isTrue();
            assertThat(pinned.isRegularFile("sub")).isFalse();
            assertThat(pinned.listNames()).containsExactly("empty.bin", "renamed.txt", "sub");

            pinned.deleteIfExists("empty.bin");
            pinned.deleteIfExists("empty.bin");
            assertThat(pinned.listNames()).containsExactly("renamed.txt", "sub");
            pinned.verifyUnchanged();
        }
        closed.close();
        assertThatThrownBy(closed::listNames).isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.readAllBytes("renamed.txt", 100))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.writeAtomic("x.txt", new byte[0]))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.moveWithin("renamed.txt", "y.txt"))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.deleteIfExists("renamed.txt"))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.openDirectory("sub"))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.isRegularFile("renamed.txt"))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(() -> closed.isDirectory("sub"))
                .isInstanceOf(ClosedDirectoryStreamException.class);
        assertThatThrownBy(closed::verifyUnchanged).isInstanceOf(ClosedDirectoryStreamException.class);
    }

    @Test
    @DisplayName("open rejects missing paths and regular files; readAllBytes enforces maxBytes; moveWithin rejects directories")
    void enforcesSizeAndTypeBoundaries(@TempDir Path temp) throws IOException {
        Path file = Files.writeString(temp.resolve("plain.txt"), "hello");
        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(null)) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(temp.resolve("absent"))) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(NoSuchFileException.class);
        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(file)) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(FileSystemException.class);

        Path root = Files.createDirectory(temp.resolve("dir"));
        Files.createDirectory(root.resolve("child-dir"));
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            pinned.writeAtomic("payload.bin", new byte[] {1, 2, 3, 4, 5});
            assertThatThrownBy(() -> pinned.readAllBytes("payload.bin", 4)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.readAllBytes("payload.bin", -1))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> pinned.readAllBytes("missing.bin", 10)).isInstanceOf(NoSuchFileException.class);
            assertThatThrownBy(() -> pinned.readAllBytes("child-dir", 10)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.openDirectory("payload.bin")).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.writeAtomic("child-dir", new byte[] {1}))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("child-dir", "target.bin"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("payload.bin", "child-dir"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("absent.bin", "target.bin"))
                    .isInstanceOf(NoSuchFileException.class);
            pinned.deleteIfExists("child-dir");
            assertThat(pinned.isDirectory("child-dir")).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "   ", ".", "..", "a/b", "a\\b", "a:b", "a\0b", "../escape", "file.", "file ", "CON", "NUL.txt", "COM1",
            "LPT¹"
    })
    @DisplayName("child operations reject unsafe single-segment names")
    void rejectsUnsafeChildNames(String badName, @TempDir Path temp) throws IOException {
        Path root = Files.createDirectory(temp.resolve("safe"));
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            pinned.writeAtomic("ok.txt", new byte[] {1});
            assertThatThrownBy(() -> pinned.openDirectory(badName)).isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.readAllBytes(badName, 10)).isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.writeAtomic(badName, new byte[] {1}))
                    .isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.moveWithin(badName, "ok.txt")).isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.moveWithin("ok.txt", badName)).isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.deleteIfExists(badName)).isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.isRegularFile(badName)).isInstanceOf(InvalidPathException.class);
            assertThatThrownBy(() -> pinned.isDirectory(badName)).isInstanceOf(InvalidPathException.class);
        }
    }

    @Test
    @DisplayName("path swap is either blocked by the pinned handle or detected by verifyUnchanged and child operations")
    void detectsOrBlocksDirectorySwap(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("live"));
        Path moved = temp.resolve("moved");
        try (PinnedDirectory pinned = PinnedDirectory.open(target)) {
            pinned.writeAtomic("marker.txt", "original".getBytes(StandardCharsets.UTF_8));
            boolean renamed;
            try {
                Files.move(target, moved);
                renamed = true;
            } catch (FileSystemException blockedByPin) {
                renamed = false;
            }
            if (!renamed) {
                assertThat(Files.exists(moved)).isFalse();
                pinned.verifyUnchanged();
                assertThat(pinned.readAllBytes("marker.txt", 64))
                        .isEqualTo("original".getBytes(StandardCharsets.UTF_8));
            } else {
                Files.createDirectory(target);
                assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class);
                assertThatThrownBy(() -> pinned.readAllBytes("marker.txt", 64))
                        .isInstanceOf(FileSystemException.class);
            }
        }
    }

    @Test
    @DisplayName("WindowsPinnedDirectory seam enforces share flags, reparse refusal, atomic write, disposition delete and swap detection")
    void windowsBoundarySeamChecksContract() throws IOException {
        FakeKernel32 fake = new FakeKernel32();
        Path logical = Path.of("C:\\staged");
        fake.addDirectory("C:\\staged", "\\\\?\\C:\\staged", 101, 2, 3, false);

        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, logical)) {
            assertThat(fake.lastDirShareMode & WindowsPinnedDirectory.FILE_SHARE_DELETE).isZero();
            assertThat(fake.lastDirFlags & WindowsPinnedDirectory.FILE_FLAG_BACKUP_SEMANTICS).isNotZero();
            assertThat(fake.lastDirFlags & WindowsPinnedDirectory.FILE_FLAG_OPEN_REPARSE_POINT).isNotZero();

            fake.partialWriteStep = 3;
            byte[] payload = "0123456789".getBytes(StandardCharsets.UTF_8);
            pinned.writeAtomic("item.bin", payload);
            assertThat(fake.lastMoveFlags).isEqualTo(
                    WindowsPinnedDirectory.MOVEFILE_REPLACE_EXISTING | WindowsPinnedDirectory.MOVEFILE_WRITE_THROUGH);
            assertThat(fake.flushCount).isEqualTo(1);
            assertThat(pinned.readAllBytes("item.bin", 10)).isEqualTo(payload);
            assertThatThrownBy(() -> pinned.readAllBytes("item.bin", 5)).isInstanceOf(FileSystemException.class);

            fake.addEntry("\\\\?\\C:\\staged\\linkdir",
                    WindowsPinnedDirectory.FILE_ATTRIBUTE_DIRECTORY | WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT,
                    new byte[0], 101, 9, 9);
            assertThat(pinned.isDirectory("linkdir")).isFalse();
            assertThat(pinned.isRegularFile("linkdir")).isFalse();
            assertThatThrownBy(() -> pinned.openDirectory("linkdir")).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.readAllBytes("linkdir", 10)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.writeAtomic("linkdir", new byte[] {1}))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("linkdir", "dest.bin"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("item.bin", "linkdir"))
                    .isInstanceOf(FileSystemException.class);
            int dispositionBefore = fake.dispositionDeletes;
            assertThatThrownBy(() -> pinned.deleteIfExists("linkdir")).isInstanceOf(FileSystemException.class);
            assertThat(fake.dispositionDeletes).isEqualTo(dispositionBefore);
            assertThat(fake.entries).containsKey("\\\\?\\C:\\staged\\linkdir");

            pinned.deleteIfExists("item.bin");
            assertThat(fake.dispositionDeletes).isEqualTo(dispositionBefore + 1);
            assertThat(fake.entries).doesNotContainKey("\\\\?\\C:\\staged\\item.bin");

            // Flush failure cleans up temp file without leaving partial entries behind.
            fake.failFlush = true;
            assertThatThrownBy(() -> pinned.writeAtomic("broken.bin", payload)).isInstanceOf(IOException.class);
            fake.failFlush = false;
            assertThat(fake.entries.keySet())
                    .noneMatch(key -> key.contains(".pinned-") || key.endsWith("broken.bin"));

            // Swap probe file index and verify detection.
            fake.probeFileIndexLow = 999;
            assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class);
            fake.probeFileIndexLow = null;

            // Swap probe volume serial and verify detection.
            fake.probeVolumeSerial = 777;
            assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class);
            fake.probeVolumeSerial = null;

            // Swap probe final path and verify detection.
            fake.probeFinalPath = "\\\\?\\C:\\swapped";
            assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class);
            fake.probeFinalPath = null;

            // Replace probe path with reparse point and verify detection.
            fake.probeAttributes = WindowsPinnedDirectory.FILE_ATTRIBUTE_DIRECTORY
                    | WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT;
            assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class);
        }

        assertThat(WindowsPinnedDirectory.linkKernel32(() -> {
            throw new UnsatisfiedLinkError("missing");
        })).isNull();
        assertThatThrownBy(() -> WindowsPinnedDirectory.linkKernel32(() -> {
            throw new IllegalStateException("broken");
        })).isInstanceOf(IllegalStateException.class);
    }

    private static final class Entry {
        int attributes;
        byte[] data;
        final int volumeSerial;
        final int indexHigh;
        final int indexLow;
        final String finalPath;

        Entry(int attributes, byte[] data, int volumeSerial, int indexHigh, int indexLow, String finalPath) {
            this.attributes = attributes;
            this.data = data;
            this.volumeSerial = volumeSerial;
            this.indexHigh = indexHigh;
            this.indexLow = indexLow;
            this.finalPath = finalPath;
        }
    }

    private static final class HandleState {
        final String key;
        final boolean probe;
        int readOffset;
        boolean deleteOnClose;

        HandleState(String key, boolean probe) {
            this.key = key;
            this.probe = probe;
        }
    }

    private static final class FakeKernel32 implements WindowsPinnedDirectory.Kernel32 {

        private final Map<String, Entry> entries = new HashMap<>();
        private final Map<Long, HandleState> handles = new HashMap<>();
        private final AtomicInteger nextHandle = new AtomicInteger(10);
        int lastDirShareMode;
        int lastDirFlags;
        int lastMoveFlags;
        int flushCount;
        int dispositionDeletes;
        boolean failFlush;
        int partialWriteStep = Integer.MAX_VALUE;
        @Nullable Integer probeFileIndexLow;
        @Nullable Integer probeVolumeSerial;
        @Nullable Integer probeAttributes;
        @Nullable String probeFinalPath;

        void addDirectory(String logicalPath, String finalPath, int volume, int indexHigh, int indexLow,
                boolean reparse) {
            int attrs = WindowsPinnedDirectory.FILE_ATTRIBUTE_DIRECTORY
                    | (reparse ? WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT : 0);
            Entry entry = new Entry(attrs, new byte[0], volume, indexHigh, indexLow, finalPath);
            entries.put(logicalPath, entry);
            entries.put(finalPath, entry);
        }

        void addEntry(String path, int attrs, byte[] data, int volume, int indexHigh, int indexLow) {
            entries.put(path, new Entry(attrs, data, volume, indexHigh, indexLow, path));
        }

        @Override
        public Pointer CreateFileW(Pointer lpFileName, int dwDesiredAccess, int dwShareMode,
                @Nullable Pointer lpSecurityAttributes, int dwCreationDisposition, int dwFlagsAndAttributes,
                @Nullable Pointer hTemplateFile) {
            String path = lpFileName.getWideString(0);
            if ((dwDesiredAccess & WindowsPinnedDirectory.FILE_LIST_DIRECTORY) != 0) {
                lastDirShareMode = dwShareMode;
                lastDirFlags = dwFlagsAndAttributes;
            }
            if (dwCreationDisposition == WindowsPinnedDirectory.CREATE_NEW) {
                if (entries.containsKey(path)) {
                    Native.setLastError(183);
                    return Pointer.createConstant(-1L);
                }
                entries.put(path, new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_NORMAL, new byte[0], 101, 1,
                        nextHandle.get(), path));
                long id = nextHandle.getAndIncrement();
                handles.put(id, new HandleState(path, false));
                return Pointer.createConstant(id);
            }
            if (!entries.containsKey(path)) {
                Native.setLastError(WindowsPinnedDirectory.ERROR_FILE_NOT_FOUND);
                return Pointer.createConstant(-1L);
            }
            boolean isProbe = dwDesiredAccess == WindowsPinnedDirectory.FILE_READ_ATTRIBUTES
                    && (dwShareMode & WindowsPinnedDirectory.FILE_SHARE_DELETE) != 0
                    && !path.startsWith("\\\\?\\");
            long id = nextHandle.getAndIncrement();
            handles.put(id, new HandleState(path, isProbe));
            return Pointer.createConstant(id);
        }

        @Override
        public int GetFileInformationByHandle(Pointer hFile, WindowsPinnedDirectory.ByHandleFileInformation info) {
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            if (state == null) {
                Native.setLastError(6);
                return 0;
            }
            Entry entry = entries.get(state.key);
            if (entry == null) {
                Native.setLastError(WindowsPinnedDirectory.ERROR_FILE_NOT_FOUND);
                return 0;
            }
            info.dwFileAttributes = state.probe && probeAttributes != null ? probeAttributes : entry.attributes;
            info.dwVolumeSerialNumber = state.probe && probeVolumeSerial != null ? probeVolumeSerial : entry.volumeSerial;
            info.nFileIndexHigh = entry.indexHigh;
            info.nFileIndexLow = state.probe && probeFileIndexLow != null ? probeFileIndexLow : entry.indexLow;
            info.nFileSizeHigh = 0;
            info.nFileSizeLow = entry.data.length;
            info.nNumberOfLinks = 1;
            return 1;
        }

        @Override
        public int GetFinalPathNameByHandleW(Pointer hFile, char[] lpszFilePath, int cchFilePath, int dwFlags) {
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            if (state == null) {
                Native.setLastError(6);
                return 0;
            }
            Entry entry = entries.get(state.key);
            String path = state.probe && probeFinalPath != null ? probeFinalPath : entry.finalPath;
            if (path.length() >= cchFilePath) {
                return path.length() + 1;
            }
            path.getChars(0, path.length(), lpszFilePath, 0);
            lpszFilePath[path.length()] = '\0';
            return path.length();
        }

        @Override
        public int ReadFile(Pointer hFile, Pointer lpBuffer, int nNumberOfBytesToRead,
                IntByReference lpNumberOfBytesRead, @Nullable Pointer lpOverlapped) {
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            Entry entry = entries.get(state.key);
            int remaining = entry.data.length - state.readOffset;
            if (remaining <= 0) {
                lpNumberOfBytesRead.setValue(0);
                return 1;
            }
            int count = Math.min(remaining, nNumberOfBytesToRead);
            lpBuffer.write(0, entry.data, state.readOffset, count);
            state.readOffset += count;
            lpNumberOfBytesRead.setValue(count);
            return 1;
        }

        @Override
        public int WriteFile(Pointer hFile, Pointer lpBuffer, int nNumberOfBytesToWrite,
                IntByReference lpNumberOfBytesWritten, @Nullable Pointer lpOverlapped) {
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            Entry entry = entries.get(state.key);
            int count = Math.min(nNumberOfBytesToWrite, partialWriteStep);
            byte[] chunk = lpBuffer.getByteArray(0, count);
            byte[] grown = Arrays.copyOf(entry.data, entry.data.length + count);
            System.arraycopy(chunk, 0, grown, entry.data.length, count);
            entry.data = grown;
            lpNumberOfBytesWritten.setValue(count);
            return 1;
        }

        @Override
        public int FlushFileBuffers(Pointer hFile) {
            if (failFlush) {
                Native.setLastError(5);
                return 0;
            }
            flushCount++;
            return 1;
        }

        @Override
        public int SetFileInformationByHandle(Pointer hFile, int fileInformationClass,
                WindowsPinnedDirectory.FileDispositionInfo lpFileInformation, int dwBufferSize) {
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            if (fileInformationClass == WindowsPinnedDirectory.FILE_DISPOSITION_INFO
                    && lpFileInformation.deleteFile != 0) {
                state.deleteOnClose = true;
                dispositionDeletes++;
            }
            return 1;
        }

        @Override
        public int MoveFileExW(Pointer lpExistingFileName, Pointer lpNewFileName, int dwFlags) {
            String src = lpExistingFileName.getWideString(0);
            String dst = lpNewFileName.getWideString(0);
            lastMoveFlags = dwFlags;
            Entry entry = entries.remove(src);
            if (entry == null) {
                Native.setLastError(WindowsPinnedDirectory.ERROR_FILE_NOT_FOUND);
                return 0;
            }
            entries.put(dst, new Entry(entry.attributes, entry.data, entry.volumeSerial,
                    entry.indexHigh, entry.indexLow, dst));
            return 1;
        }

        @Override
        public Pointer FindFirstFileW(Pointer lpFileName, WindowsPinnedDirectory.Win32FindDataW lpFindFileData) {
            Native.setLastError(WindowsPinnedDirectory.ERROR_FILE_NOT_FOUND);
            return Pointer.createConstant(-1L);
        }

        @Override
        public int FindNextFileW(Pointer hFindFile, WindowsPinnedDirectory.Win32FindDataW lpFindFileData) {
            Native.setLastError(WindowsPinnedDirectory.ERROR_NO_MORE_FILES);
            return 0;
        }

        @Override
        public int FindClose(Pointer hFindFile) {
            return 1;
        }

        @Override
        public int CloseHandle(Pointer hObject) {
            HandleState removed = handles.remove(Pointer.nativeValue(hObject));
            if (removed != null && removed.deleteOnClose) {
                entries.remove(removed.key);
            }
            return 1;
        }
    }
}
