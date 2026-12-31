// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.InMemoryFileSystem;

@VeridgerKind("UNIT")
class PinnedDirectoryTest {

    /** The folder of the fake kernel. */
    private static final Path STAGED = Path.of("C:\\staged");
    /** {@link #STAGED} as the kernel is asked for it, and as it names it. */
    private static final String STAGED_FINAL = "\\\\?\\C:\\staged";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7212")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7213")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7214")
    @ParameterizedTest
    @ValueSource(strings = {
            "", "   ", ".", "..", "a/b", "a\\b", "a:b", "a\0b", "../escape", "file.", "file ", "CON", "NUL.txt", "COM1",
            "LPT¹", "CLOCK$", "clock$.txt", "a\u202Etxt.exe", "\u2066a", "a\u200F"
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7215")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7216")
    @Test
    @DisplayName("WindowsPinnedDirectory seam enforces share flags, reparse refusal, atomic write, disposition delete and swap detection")
    void windowsBoundarySeamChecksContract() throws IOException {
        FakeKernel32 fake = new FakeKernel32();

        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
            assertThat(fake.lastDirShareMode & WindowsPinnedDirectory.FILE_SHARE_DELETE).isZero();
            assertThat(fake.lastDirFlags & WindowsPinnedDirectory.FILE_FLAG_BACKUP_SEMANTICS).isNotZero();
            assertThat(fake.lastDirFlags & WindowsPinnedDirectory.FILE_FLAG_OPEN_REPARSE_POINT).isNotZero();

            fake.partialWriteStep = 3;
            byte[] payload = "0123456789".getBytes(StandardCharsets.UTF_8);
            pinned.writeAtomic("item.bin", payload);
            assertThat(fake.renames).as("nothing was there, so the rename has no right to replace").containsExactly(
                    new Rename(WindowsPinnedDirectory.FILE_RENAME_INFO_EX,
                            WindowsPinnedDirectory.FILE_RENAME_FLAG_POSIX_SEMANTICS, STAGED_FINAL + "\\item.bin"));
            assertThat(fake.flushCount).isEqualTo(1);
            assertThat(pinned.readAllBytes("item.bin", 10)).isEqualTo(payload);
            assertThatThrownBy(() -> pinned.readAllBytes("item.bin", 5)).isInstanceOf(FileSystemException.class);

            fake.addDirectory("\\\\?\\C:\\staged\\linkdir", "\\\\?\\C:\\staged\\linkdir", 9).attributes |=
                    WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT;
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
            pinned.verifyUnchanged();
        }

        // a flush that fails cleans up the temporary file and leaves no partial entry behind
        FakeKernel32 full = new FakeKernel32();
        full.failFlush = 5;
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(full, STAGED)) {
            assertThatThrownBy(() -> pinned.writeAtomic("broken.bin", new byte[] {1})).isInstanceOf(IOException.class);
        }
        assertThat(full.entries.keySet()).noneMatch(key -> key.contains(".pinned-") || key.endsWith("broken.bin"));

        // the path leads to another file index, another volume, another final path or a link once the folder is open
        for (Consumer<FakeKernel32> swap : List.<Consumer<FakeKernel32>>of(
                kernel -> kernel.probeFileIndexLow = 999,
                kernel -> kernel.probeVolumeSerial = 777,
                kernel -> kernel.probeFinalPath = "\\\\?\\C:\\swapped",
                kernel -> kernel.probeAttributes = WindowsPinnedDirectory.FILE_ATTRIBUTE_DIRECTORY
                        | WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT)) {
            FakeKernel32 swapped = new FakeKernel32();
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(swapped, STAGED)) {
                pinned.verifyUnchanged();
                swap.accept(swapped);
                assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class);
            }
        }

        assertThat(WindowsPinnedDirectory.linkKernel32(() -> {
            throw new UnsatisfiedLinkError("missing");
        })).isNull();
        assertThatThrownBy(() -> WindowsPinnedDirectory.linkKernel32(() -> {
            throw new IllegalStateException("broken");
        })).isInstanceOf(IllegalStateException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWS206")
    @Test
    @DisplayName("content that comes in small pieces is written to a new file in pieces of 1 MiB, so that few writes wait "
            + "for the disk")
    void smallPiecesAreGatheredIntoFewWrites() throws IOException {
        FakeKernel32 fake = new FakeKernel32();
        byte[] piece = new byte[8192];
        Arrays.fill(piece, (byte) 'a');
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
            pinned.writeAtomic("item.bin", NewFileMode.PRIVATE, out -> {
                for (int count = 0; count < 200; count++) {
                    out.write(piece);
                }
            });

            assertThat(fake.writeCount).isEqualTo(2);
            assertThat(pinned.readAllBytes("item.bin", Integer.MAX_VALUE)).hasSize(200 * piece.length).containsOnly('a');
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8421")
    @Test
    @DisplayName("a final path whose length the system gives above the range of an int refuses the folder with an I/O error")
    void aFinalPathLengthBeyondAnIntIsRefused() {
        FakeKernel32 fake = new FakeKernel32();
        fake.finalPathAnswer = -1;
        assertThatThrownBy(() -> {
            try (var _ = WindowsPinnedDirectory.open(fake, STAGED)) {
                throw new AssertionError("the folder was opened");
            }
        }).isInstanceOf(IOException.class).hasMessageContaining("no length that a path can have");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8430")
    @ParameterizedTest
    @ValueSource(ints = {Integer.MAX_VALUE, WindowsPinnedDirectory.MAX_PATH_CHARS})
    @DisplayName("a final path length at or above the longest a path can have refuses the folder before a buffer is made")
    void aFinalPathAtOrAboveTheLongestIsRefused(int length) {
        FakeKernel32 fake = new FakeKernel32();
        fake.finalPathAnswer = length;
        assertThatThrownBy(() -> {
            try (var _ = WindowsPinnedDirectory.open(fake, STAGED)) {
                throw new AssertionError("the folder was opened");
            }
        }).isInstanceOf(IOException.class).hasMessageContaining("exceeded maximum path length");
        assertThat(fake.handles).as("every handle is closed").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8431")
    @Test
    @DisplayName("a final path one character below the longest is asked for with a buffer of the longest and read")
    void aFinalPathBelowTheLongestIsRead() {
        FakeKernel32 fake = new FakeKernel32();
        fake.finalPathAnswer = WindowsPinnedDirectory.MAX_PATH_CHARS - 1;
        // the path that is read is not the one of the folder, so the folder is refused for that and not for its length
        assertThatThrownBy(() -> {
            try (var _ = WindowsPinnedDirectory.open(fake, STAGED)) {
                throw new AssertionError("the folder was opened");
            }
        }).isInstanceOf(IOException.class).hasMessageNotContaining("maximum path length");
        assertThat(fake.lastFinalPathCapacity).isEqualTo(WindowsPinnedDirectory.MAX_PATH_CHARS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7217")
    @Test
    @DisplayName("a file that has another name is refused by its open handle: read, moved, replaced, deleted and asked for as a file, "
            + "and nothing is renamed or deleted")
    void windowsBoundaryRefusesHardLinks() throws IOException {
        FakeKernel32 fake = new FakeKernel32();
        fake.addFile("plain.bin", 1);
        fake.addFile("linked.bin", 2);
        ByteArrayOutputStream copied = new ByteArrayOutputStream();
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
            for (ThrowingCallable refused : new ThrowingCallable[] {() -> pinned.readAllBytes("linked.bin", 10),
                    () -> pinned.copyTo("linked.bin", 10, copied),
                    () -> pinned.isRegularFile("linked.bin"), () -> pinned.moveWithin("linked.bin", "other.bin"),
                    () -> pinned.moveWithin("linked.bin", "linked.bin"), () -> pinned.moveWithin("plain.bin", "linked.bin"),
                    () -> pinned.writeAtomic("linked.bin", new byte[] {1}), () -> pinned.deleteIfExists("linked.bin")}) {
                assertThatThrownBy(refused).isInstanceOf(FileSystemException.class).hasMessageContaining("hard link");
            }
            assertThat(pinned.isRegularFile("plain.bin")).isTrue();
            assertThat(pinned.isDirectory("linked.bin")).isFalse();
        }
        assertThat(copied.size()).as("no byte of a refused file is copied").isZero();
        assertThat(fake.renames).isEmpty();
        assertThat(fake.dispositionDeletes).isZero();
        assertThat(fake.handles).as("every handle is closed").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7218")
    @Test
    @DisplayName("an entry that takes the name of the target after it was looked at is looked at as well: a link or a second name is "
            + "refused and the temporary file is gone, a plain file is replaced, and a name that keeps coming and going is an error")
    void windowsBoundaryLooksAtATargetThatAppears() throws IOException {
        String target = STAGED_FINAL + "\\item.bin";
        for (Entry intruder : new Entry[] {
                new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT, new byte[0], 101, 8, 1, target),
                new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_DIRECTORY, new byte[0], 101, 8, 2, target),
                new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_NORMAL, new byte[0], 101, 8, 3, target).named(2)}) {
            FakeKernel32 fake = new FakeKernel32();
            fake.beforeRename = () -> fake.entries.put(target, intruder);
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
                assertThatThrownBy(() -> pinned.writeAtomic("item.bin", new byte[] {1})).isInstanceOf(FileSystemException.class);
            }
            assertThat(fake.entries).containsEntry(target, intruder);
            assertThat(fake.entries.keySet()).noneMatch(key -> key.contains(".pinned-"));
            assertThat(fake.handles).isEmpty();
        }

        FakeKernel32 plain = new FakeKernel32();
        plain.beforeRename = () -> plain.addFile("item.bin", 1);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(plain, STAGED)) {
            pinned.writeAtomic("item.bin", new byte[] {7});
            assertThat(pinned.readAllBytes("item.bin", 1)).containsExactly(7);
        }

        FakeKernel32 flapping = new FakeKernel32();
        flapping.addFile("source.bin", 1);
        flapping.renameErrors.put(WindowsPinnedDirectory.FILE_RENAME_INFO_EX, WindowsPinnedDirectory.ERROR_ALREADY_EXISTS);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(flapping, STAGED)) {
            assertThatThrownBy(() -> pinned.moveWithin("source.bin", "item.bin")).isInstanceOf(FileAlreadyExistsException.class);
        }
        assertThat(flapping.renames).hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7219")
    @Test
    @DisplayName("a volume without POSIX renames is asked for the plain rename; another error of the rename is told with its number "
            + "and leaves neither a temporary file nor an open handle")
    void windowsBoundaryFallsBackToThePlainRename() throws IOException {
        for (int unsupported : new int[] {WindowsPinnedDirectory.ERROR_INVALID_FUNCTION,
                WindowsPinnedDirectory.ERROR_NOT_SUPPORTED, WindowsPinnedDirectory.ERROR_INVALID_PARAMETER}) {
            FakeKernel32 fake = new FakeKernel32();
            fake.addFile("item.bin", 1);
            fake.renameErrors.put(WindowsPinnedDirectory.FILE_RENAME_INFO_EX, unsupported);
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
                pinned.writeAtomic("item.bin", new byte[] {7});
                assertThat(pinned.readAllBytes("item.bin", 1)).containsExactly(7);
            }
            assertThat(fake.renames.getLast()).isEqualTo(new Rename(WindowsPinnedDirectory.FILE_RENAME_INFO,
                    WindowsPinnedDirectory.FILE_RENAME_FLAG_REPLACE_IF_EXISTS, STAGED_FINAL + "\\item.bin"));
        }

        FakeKernel32 denied = new FakeKernel32();
        denied.renameErrors.put(WindowsPinnedDirectory.FILE_RENAME_INFO_EX, 5);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(denied, STAGED)) {
            assertThatThrownBy(() -> pinned.writeAtomic("item.bin", new byte[] {7})).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("rename").hasMessageContaining("error 5");
        }
        assertThat(denied.renames).hasSize(1);
        assertThat(denied.entries.keySet()).noneMatch(key -> key.contains(".pinned-") || key.endsWith("item.bin"));
        assertThat(denied.handles).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7220")
    @Test
    @DisplayName("a failure to close or to clean up is kept as a suppressed exception of what failed before, with its error number, "
            + "and is thrown itself when nothing else failed")
    void windowsBoundaryKeepsTheFirstFailure() throws IOException {
        FakeKernel32 fake = new FakeKernel32();
        fake.addFile("item.bin", 1);
        fake.addFile("linked.bin", 2);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
            fake.failClose = path -> path.contains(".pinned-");
            fake.failFlush = 1117;
            fake.failDisposition = 5;
            assertThatThrownBy(() -> pinned.writeAtomic("new.bin", new byte[] {1}))
                    .hasMessageContaining("FlushFileBuffers failed with error 1117")
                    .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage).satisfiesExactly(
                            delete -> assertThat(delete).contains("(delete) failed with error 5"),
                            close -> assertThat(close).contains("CloseHandle failed with error 6")));
            fake.failFlush = 0;
            fake.failDisposition = 0;

            fake.failClose = path -> path.endsWith(".bin");
            assertThatThrownBy(() -> pinned.readAllBytes("linked.bin", 10)).hasMessageContaining("hard link")
                    .satisfies(PinnedDirectoryTest::suppressesTheCloseFailure);
            assertThatThrownBy(() -> pinned.moveWithin("linked.bin", "other.bin")).hasMessageContaining("hard link")
                    .satisfies(PinnedDirectoryTest::suppressesTheCloseFailure);
            assertThatThrownBy(() -> pinned.deleteIfExists("linked.bin")).hasMessageContaining("hard link")
                    .satisfies(PinnedDirectoryTest::suppressesTheCloseFailure);
            fake.readFailure = new IllegalStateException("read broke");
            assertThatThrownBy(() -> pinned.readAllBytes("item.bin", 10)).isSameAs(fake.readFailure)
                    .satisfies(PinnedDirectoryTest::suppressesTheCloseFailure);
            fake.readFailure = null;
            for (ThrowingCallable done : new ThrowingCallable[] {() -> pinned.readAllBytes("item.bin", 10),
                    () -> pinned.isRegularFile("item.bin"), () -> pinned.deleteIfExists("item.bin")}) {
                assertThatThrownBy(done).isInstanceOf(FileSystemException.class)
                        .hasMessageContaining("CloseHandle failed with error 6")
                        .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
            }
            fake.failClose = _ -> false;
            fake.failFindClose = true;
            assertThatThrownBy(pinned::listNames).hasMessageContaining("FindClose failed with error 6");
            fake.failClose = STAGED_FINAL::equals;
            assertThatThrownBy(pinned::close).hasMessageContaining("CloseHandle failed with error 6");
        }

        FakeKernel32 aFile = new FakeKernel32();
        aFile.entries.put(STAGED_FINAL,
                new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_NORMAL, new byte[0], 101, 2, 3, STAGED_FINAL));
        aFile.failClose = STAGED_FINAL::equals;
        assertThatThrownBy(() -> openAndFail(aFile, STAGED)).hasMessageContaining("not a directory")
                .satisfies(PinnedDirectoryTest::suppressesTheCloseFailure);
    }

    /** Keeps what it gets and the size of the largest piece; {@code failure} is thrown once {@code failAfter} bytes are there. */
    @RequiredArgsConstructor
    private static final class Pieces extends OutputStream {

        private final ByteArrayOutputStream content = new ByteArrayOutputStream();
        private final int failAfter;
        private final IOException failure = new IOException("no room for the copy");
        private int largest;
        private boolean closed;

        @Override
        public void write(int value) throws IOException {
            write(new byte[] {(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (content.size() >= failAfter) {
                throw failure;
            }
            content.write(bytes, offset, length);
            largest = Math.max(largest, length);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7221")
    @Test
    @DisplayName("copyTo hands a file over in small pieces, refuses one that is larger than the limit, is a directory or is missing, "
            + "passes a failure of the target on, and leaves the file free afterwards")
    void copiesAFileInPieces(@TempDir Path temp) throws IOException {
        byte[] content = new byte[1_000_003];
        new Random(7).nextBytes(content);
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path file = Files.write(root.resolve("large.bin"), content);
        Files.createDirectory(root.resolve("folder"));
        try (PinnedDirectory pinned = PinnedDirectory.open(root); Pieces whole = new Pieces(Integer.MAX_VALUE);
                Pieces tooLarge = new Pieces(Integer.MAX_VALUE); Pieces noRoom = new Pieces(100_000)) {
            pinned.copyTo("large.bin", content.length, whole);
            assertThat(whole.content.toByteArray()).isEqualTo(content);
            assertThat(whole.largest).as("the largest piece that was in memory").isLessThanOrEqualTo(64 * 1024);
            assertThat(whole.closed).isFalse();

            assertThatThrownBy(() -> pinned.copyTo("large.bin", content.length - 1, tooLarge))
                    .isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("larger than " + (content.length - 1) + " bytes");
            assertThat(tooLarge.content.size()).isLessThan(content.length);

            assertThatThrownBy(() -> pinned.copyTo("large.bin", content.length, noRoom)).isSameAs(noRoom.failure);

            assertThatThrownBy(() -> pinned.copyTo("folder", 10, whole)).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("not a regular file");
            assertThatThrownBy(() -> pinned.copyTo("missing.bin", 10, whole)).isInstanceOf(NoSuchFileException.class);
            assertThatThrownBy(() -> pinned.copyTo("large.bin", -1, whole)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> pinned.copyTo("../large.bin", 10, whole)).isInstanceOf(InvalidPathException.class);

            // Windows would not delete a file of which a handle is still open without the right to delete
            Files.delete(file);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7222")
    @Test
    @DisplayName("a file that grows past the limit while it is copied is refused, whatever size its handle told first")
    void refusesAFileThatGrowsWhileItIsCopied() throws IOException {
        FakeKernel32 fake = new FakeKernel32();
        fake.addFile("growing.bin", 1);
        Entry growing = fake.entries.get(STAGED_FINAL + "\\growing.bin");
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED); OutputStream grows = new OutputStream() {
            @Override
            public void write(int value) {
                growing.data = Arrays.copyOf(growing.data, growing.data.length + 1);
            }
        }) {
            assertThatThrownBy(() -> pinned.copyTo("growing.bin", 5, grows)).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("larger than 5 bytes");
        }
    }

    private static Path onlyNewFile(Path root) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root, "..pinned-*")) {
            Iterator<Path> found = entries.iterator();
            Path file = found.next();
            assertThat(found.hasNext()).as("one new file at a time").isFalse();
            return file;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7223")
    @Test
    @DisplayName("a content that is written in pieces replaces the file at once when it is complete; one that fails, is refused by "
            + "its writer or meets a folder in place of the file leaves the file as it was and no part of the new one")
    void replacesAFileByAContentInPieces(@TempDir Path temp) throws IOException {
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path file = Files.writeString(root.resolve("data.bin"), "old");
        byte[] piece = new byte[70_000];
        new Random(11).nextBytes(piece);
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            IOException stopped = new IOException("the source ended early");
            assertThatThrownBy(() -> pinned.writeAtomic("data.bin", NewFileMode.PRIVATE, out -> {
                out.write(piece);
                throw stopped;
            })).isSameAs(stopped).satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
            assertThat(file).hasContent("old");
            assertThat(pinned.listNames()).containsExactly("data.bin");

            List<OutputStream> kept = new ArrayList<>();
            pinned.writeAtomic("data.bin", NewFileMode.WORLD_READABLE, out -> {
                kept.add(out);
                out.write(piece, 0, 40_000);
                out.write(piece[40_000]);
                assertThat(file).as("the old file is there until the new one is complete").hasContent("old");
                out.write(piece, 40_001, piece.length - 40_001);
            });
            assertThat(file).hasBinaryContent(piece);
            assertThatThrownBy(() -> kept.getFirst().write(1)).isInstanceOf(IOException.class)
                    .hasMessageContaining("has ended");
            assertThat(file).hasBinaryContent(piece);

            assertThatThrownBy(() -> pinned.writeAtomic("data.bin", NewFileMode.PRIVATE, out -> {
                out.write(1);
                Files.delete(file);
                Files.createDirectory(file);
            })).isInstanceOfSatisfying(FileSystemException.class, refused -> assertThat(refused.getReason())
                    .as("Windows, and a host with a directory stream").isIn("not a regular file", "target is a directory"));
            assertThat(file).isEmptyDirectory();
            assertThat(pinned.listNames()).containsExactly("data.bin");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7224")
    @Test
    @DisplayName("another file that takes the place of the new one while it is written never gets the name and is not deleted: "
            + "the host refuses to replace an open file, or the write is refused")
    void aSwappedNewFileNeverGetsTheName(@TempDir Path temp) throws IOException {
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path file = Files.writeString(root.resolve("data.bin"), "old");
        AtomicBoolean swapped = new AtomicBoolean();
        boolean refused = false;
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            try {
                pinned.writeAtomic("data.bin", NewFileMode.PRIVATE, out -> {
                    out.write("new".getBytes(StandardCharsets.UTF_8));
                    Path written = onlyNewFile(root);
                    try {
                        Files.move(Files.writeString(temp.resolve("other"), "another"), written,
                                StandardCopyOption.REPLACE_EXISTING);
                        swapped.set(true);
                    } catch (FileSystemException held) {
                        assertThat(written).as("the open file is still there: %s", held.getMessage()).exists();
                    }
                });
            } catch (FileSystemException changed) {
                assertThat(changed).hasMessageContaining("changed while it was written");
                refused = true;
            }
            if (swapped.get()) {
                // the file that took the name of the new one is not ours to delete
                List<String> names = pinned.listNames();
                assertThat(names).hasSize(2).contains("data.bin");
                assertThat(root.resolve(names.stream().filter(name -> !"data.bin".equals(name)).findFirst().orElseThrow()))
                        .hasContent("another");
            } else {
                assertThat(pinned.listNames()).containsExactly("data.bin");
            }
        }
        assertThat(file).hasContent(swapped.get() ? "old" : "new");
        assertThat(refused).as("refused exactly when it was swapped").isEqualTo(swapped.get());
    }

    /** A protection that lets a test look at the new file, which has {@code own}. */
    private record Settling(NewFile.Protection own, Look look) implements NewFile.Protection {

        @FunctionalInterface
        private interface Look {
            void at(Path file) throws IOException;
        }

        @Override
        public FileAttribute<?>[] fileAttributes() {
            return own.fileAttributes();
        }

        @Override
        public void settle(Path file) throws IOException {
            own.settle(file);
            look.at(file);
        }
    }

    /** The protection of {@code file}; one that asks for nothing where its mode alone makes it private. */
    private static NewFile.Protection protectionOf(NewFile file) {
        NewFile.Protection own = file.protection();
        return own != null ? own : new NewFile.Protection() {
            @Override
            public FileAttribute<?>[] fileAttributes() {
                return new FileProtection.Posix().fileAttributes();
            }

            @Override
            public void settle(Path created) {
                assertThat(created).isEmptyFile();
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7225")
    @Test
    @DisplayName("a protected file is private to this account before its first byte and stays so under its name; a refused protection "
            + "leaves the old file, and the name of the new one starts with two dots")
    void protectsANewFileBeforeItsFirstByte(@TempDir Path temp) throws IOException {
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path file = Files.writeString(root.resolve("secret"), "old");
        NewFile ownerOnly = NewFile.ownerOnly(root);
        FileProtection expected = FileProtection.select(root,
                fileSystem -> new FileProtection.Acl(ProcessAccount.principal(fileSystem))).orElseThrow();
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            IOException refusal = new IOException("open to another account");
            assertThatThrownBy(() -> pinned.writeAtomic("secret",
                    ownerOnly.protectedBy(new Settling(protectionOf(ownerOnly), _ -> {
                        throw refusal;
                    })), out -> out.write(1))).isSameAs(refusal);
            assertThat(file).hasContent("old");
            assertThat(pinned.listNames()).containsExactly("secret");

            AtomicBoolean settled = new AtomicBoolean();
            pinned.writeAtomic("secret", ownerOnly.protectedBy(new Settling(protectionOf(ownerOnly), created -> {
                assertThat(created).isEmptyFile();
                assertThat(created.getFileName().toString()).startsWith("..");
                assertThat(expected.openExposure(created)).isEmpty();
                settled.set(true);
            })), out -> out.write("new".getBytes(StandardCharsets.UTF_8)));
            assertThat(settled).isTrue();
            assertThat(file).hasContent("new");
            assertThat(expected.openExposure(file)).isEmpty();
            assertThat(pinned.listNames()).containsExactly("secret");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7226")
    @Test
    @DisplayName("a protected file whose first channel cannot be closed is not left behind, and neither is the handle that holds it")
    void windowsBoundaryCleansUpWhenTheFirstChannelDoesNotClose(@TempDir Path temp) throws IOException {
        assumeTrue(WindowsPinnedDirectory.isSupported(), "the boundary of a Windows host");
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path faulty = new FaultFileSystem(FileSystems.getDefault()).failingCloses().wrap(root);
        WindowsPinnedDirectory.Kernel32 real = Native.load("kernel32", WindowsPinnedDirectory.Kernel32.class);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(real, faulty)) {
            assertThatThrownBy(() -> pinned.writeAtomic("secret", NewFile.ownerOnly(root), out -> out.write(1)))
                    .hasMessage("simulated CLOSE failure")
                    .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
            // the handle shares no delete, so the file can only be gone when the handle was closed
            assertThat(root).isEmptyDirectory();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7227")
    @Test
    @DisplayName("a protected file that is swapped between its creation and the handle that writes it is refused before a byte is "
            + "written to it")
    void windowsBoundaryRefusesAFileSwappedAfterItsCreation(@TempDir Path temp) throws IOException {
        assumeTrue(WindowsPinnedDirectory.isSupported(), "the boundary of a Windows host");
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path file = Files.writeString(root.resolve("secret"), "old");
        WindowsPinnedDirectory.Kernel32 real = Native.load("kernel32", WindowsPinnedDirectory.Kernel32.class);
        AtomicBoolean swapped = new AtomicBoolean();
        WindowsPinnedDirectory.Kernel32 swapping = (WindowsPinnedDirectory.Kernel32) Proxy.newProxyInstance(
                PinnedDirectoryTest.class.getClassLoader(), new Class<?>[] {WindowsPinnedDirectory.Kernel32.class},
                (_, method, args) -> {
                    if ("CreateFileW".equals(method.getName()) && ((Pointer) args[0]).getWideString(0).contains("..pinned-")
                            && swapped.compareAndSet(false, true)) {
                        Path created = onlyNewFile(root);
                        Files.move(created, temp.resolve("first"));
                        Files.createFile(created);
                    }
                    return method.invoke(real, args);
                });
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(swapping, root)) {
            assertThatThrownBy(() -> pinned.writeAtomic("secret", NewFile.ownerOnly(root), out -> out.write(1)))
                    .isInstanceOf(FileSystemException.class).hasMessageContaining("changed while it was written");
            assertThat(pinned.listNames()).containsExactly("secret");
        }
        assertThat(file).hasContent("old");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7228")
    @Test
    @DisplayName("a new file that may replace nothing leaves what has the name, also when that comes in between; one that may replace "
            + "any file takes the place of a second name and leaves the file behind it")
    void replacesOnlyWhatTheNewFileAllows(@TempDir Path temp) throws IOException {
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path taken = Files.writeString(root.resolve("taken"), "old");
        Files.createDirectory(root.resolve("folder"));
        NewFile onlyNew = NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING);
        NewFile any = NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.ANY_FILE);
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            for (String name : new String[] {"taken", "folder"}) {
                assertThatThrownBy(() -> pinned.writeAtomic(name, onlyNew, out -> out.write(1)))
                        .isInstanceOf(FileAlreadyExistsException.class);
            }
            assertThatThrownBy(() -> pinned.writeAtomic("late", onlyNew, _ -> Files.writeString(root.resolve("late"), "first")))
                    .isInstanceOf(FileAlreadyExistsException.class);
            assertThat(root.resolve("late")).hasContent("first");
            assertThatThrownBy(() -> pinned.moveWithin("late", "taken", NewFile.Existing.NOTHING))
                    .isInstanceOf(FileAlreadyExistsException.class);
            pinned.moveWithin("late", "free", NewFile.Existing.NOTHING);
            assertThat(root.resolve("free")).hasContent("first");

            Path other = Files.createLink(temp.resolve("other"), taken);
            pinned.writeAtomic("taken", any, out -> out.write("new".getBytes(StandardCharsets.UTF_8)));
            assertThat(taken).hasContent("new");
            assertThat(other).hasContent("old");
            assertThatThrownBy(() -> pinned.writeAtomic("folder", any, out -> out.write(1)))
                    .isInstanceOf(FileSystemException.class);
            assertThat(pinned.listNames()).containsExactly("folder", "free", "taken");
        }

        FakeKernel32 fake = new FakeKernel32();
        fake.beforeRename = () -> fake.addFile("item.bin", 1);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
            assertThatThrownBy(() -> pinned.writeAtomic("item.bin", onlyNew, out -> out.write(1)))
                    .isInstanceOf(FileAlreadyExistsException.class);
            assertThatThrownBy(() -> pinned.writeAtomic("item.bin", any.ownedBy(() -> "service", null), out -> out.write(1)))
                    .isInstanceOf(FileSystemException.class).hasMessageContaining("no POSIX owner and group");
        }
        assertThat(fake.entries.keySet()).noneMatch(path -> path.contains(".pinned-"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7230")
    @Test
    @DisplayName("a file with any number of names but one is refused by its open handle, and no byte of it is read")
    void windowsBoundaryAcceptsExactlyOneName() throws IOException {
        for (int names : new int[] {0, 2, -1, Integer.MIN_VALUE}) {
            FakeKernel32 fake = new FakeKernel32();
            fake.addFile("item.bin", names);
            ByteArrayOutputStream copied = new ByteArrayOutputStream();
            String reason = names == 0 ? "deleted while it was opened" : "hard link";
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, STAGED)) {
                for (ThrowingCallable refused : new ThrowingCallable[] {() -> pinned.copyTo("item.bin", 10, copied),
                        () -> pinned.isRegularFile("item.bin"), () -> pinned.writeAtomic("item.bin", new byte[] {1}),
                        () -> pinned.deleteIfExists("item.bin")}) {
                    assertThatThrownBy(refused).as("%s names", names).isInstanceOf(FileSystemException.class)
                            .hasMessageContaining(reason);
                }
            }
            assertThat(copied.size()).isZero();
            assertThat(fake.renames).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7231")
    @Test
    @DisplayName("a new file that has a second name already gets no byte of the content, and one that gets it later is emptied "
            + "before it is deleted; neither is renamed")
    void aNewFileWithASecondNameKeepsNoContent() throws IOException {
        FakeKernel32 early = new FakeKernel32();
        early.namesOfANewFile = 2;
        AtomicBoolean written = new AtomicBoolean();
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(early, STAGED)) {
            assertThatThrownBy(() -> pinned.writeAtomic("item.bin", NewFileMode.PRIVATE, _ -> written.set(true)))
                    .isInstanceOf(FileSystemException.class).hasMessageContaining("hard link");
        }
        assertThat(written).isFalse();

        FakeKernel32 late = new FakeKernel32();
        List<Entry> created = new ArrayList<>();
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(late, STAGED)) {
            assertThatThrownBy(() -> pinned.writeAtomic("item.bin", NewFileMode.PRIVATE, out -> {
                out.write(new byte[] {7, 8, 9});
                late.entries.forEach((path, entry) -> {
                    if (path.contains(".pinned-")) {
                        created.add(entry.named(2));
                    }
                });
            })).isInstanceOf(FileSystemException.class).hasMessageContaining("hard link");
        }
        assertThat(created).singleElement().satisfies(entry -> assertThat(entry.data).isEmpty());
        assertThat(late.renames).isEmpty();
        assertThat(late.entries.keySet()).noneMatch(path -> path.contains(".pinned-"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7232")
    @Test
    @DisplayName("a folder that is asked for by a name with a tilde is accepted only when the file system tells that name as its short "
            + "name")
    void windowsBoundaryChecksAShortName() throws IOException {
        Path asked = Path.of("C:\\safe\\OTHERD~1");
        String actual = "\\\\?\\C:\\safe\\other directory";
        for (String shortName : new String[] {"", "OTHERD~2"}) {
            FakeKernel32 fake = new FakeKernel32();
            fake.addDirectory("\\\\?\\C:\\safe", "\\\\?\\C:\\safe", 4);
            fake.addDirectory("\\\\?\\C:\\safe\\OTHERD~1", actual, 5);
            fake.shortNames.put(actual, shortName);
            assertOpenRefused(fake, asked, "not the one the path names");
            assertThat(fake.handles).isEmpty();

            fake.shortNames.put(actual, "otherd~1");
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, asked)) {
                pinned.verifyUnchanged();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7233")
    @Test
    @DisplayName("a drive that leads to another place is refused, unless it is a substituted drive of exactly that folder")
    void windowsBoundaryChecksADrive() throws IOException {
        Path drive = Path.of("X:\\");
        for (String device : new String[] {"\\Device\\HarddiskVolume3", "\\??\\C:\\real\\deeper", "\\??\\C:\\re"}) {
            FakeKernel32 fake = new FakeKernel32();
            fake.addDirectory("\\\\?\\X:\\", "\\\\?\\C:\\real", 6);
            fake.devices.put("X:", device);
            assertOpenRefused(fake, drive, "not the one the path names");

            fake.devices.put("X:", "\\??\\C:\\Real");
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, drive)) {
                pinned.verifyUnchanged();
            }
        }
        FakeKernel32 unknown = new FakeKernel32();
        unknown.addDirectory("\\\\?\\X:\\", "\\\\?\\C:\\real", 6);
        assertOpenRefused(unknown, drive, "QueryDosDeviceW failed with error 2");
        FakeKernel32 share = new FakeKernel32();
        share.addDirectory("\\\\?\\UNC\\host\\share\\", "\\\\?\\UNC\\other\\share", 6);
        assertOpenRefused(share, Path.of("\\\\host\\share\\"), "not the one the path names");
        assertThat(share.handles).isEmpty();
    }

    private static void suppressesTheCloseFailure(Throwable failure) {
        assertThat(failure.getSuppressed()).singleElement()
                .satisfies(close -> assertThat(close).hasMessageContaining("CloseHandle failed with error 6"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7234")
    @Test
    @DisplayName("a handle whose final path is not the entry the path names, or whose identity is not that of the path, is refused at "
            + "once and closed; a substituted drive, another case and a short name are the same place")
    void windowsBoundaryChecksWhereAHandleLed() throws IOException {
        Path nested = Path.of("C:\\safe\\staged");
        for (String elsewhere : new String[] {"\\\\?\\D:\\evil\\target", "\\\\?\\D:\\safe\\staged", "\\\\?\\C:\\staged",
                "\\\\?\\C:\\safe\\other", "\\\\?\\C:\\safe\\staged\\deeper", "\\\\?\\C:\\safe", "\\\\?\\C:\\safe\\",
                "\\\\?\\C:\\safest\\staged"}) {
            FakeKernel32 fake = new FakeKernel32();
            fake.addDirectory("\\\\?\\C:\\safe", "\\\\?\\C:\\safe", 4);
            fake.addDirectory("\\\\?\\C:\\safe\\staged", elsewhere, 5);
            assertOpenRefused(fake, nested, "not the one the path names");
            assertThat(fake.handles).as(elsewhere).isEmpty();
        }

        FakeKernel32 aboveIsAJunction = new FakeKernel32();
        aboveIsAJunction.addDirectory("\\\\?\\C:\\safe", "\\\\?\\C:\\safe", 4).attributes |=
                WindowsPinnedDirectory.FILE_ATTRIBUTE_REPARSE_POINT;
        aboveIsAJunction.addDirectory("\\\\?\\C:\\safe\\staged", "\\\\?\\C:\\safe\\staged", 5);
        assertOpenRefused(aboveIsAJunction, nested, "symbolic link or reparse point");

        FakeKernel32 swapped = new FakeKernel32();
        swapped.probeFileIndexLow = 999;
        assertOpenRefused(swapped, STAGED, "changed on disk");
        assertThat(swapped.handles).isEmpty();

        FakeKernel32 same = new FakeKernel32();
        same.addDirectory("\\\\?\\X:\\", "\\\\?\\C:\\real", 6);
        same.addDirectory("\\\\?\\X:\\SHORTN~1", "\\\\?\\C:\\real\\short name", 7);
        same.devices.put("X:", "\\??\\C:\\real");
        same.shortNames.put("\\\\?\\C:\\real\\short name", "SHORTN~1");
        same.addDirectory("\\\\?\\X:\\SHORTN~1\\CASE", "\\\\?\\C:\\real\\short name\\Case", 8);
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(same, Path.of("X:\\SHORTN~1\\CASE"))) {
            pinned.verifyUnchanged();
        }
        assertThat(same.handles).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7235")
    @Test
    @DisplayName("the kernel is given every path in its extended-length form: a drive path, a path of a share and a path that is one already")
    void windowsBoundaryOpensExtendedLengthPaths() throws IOException {
        FakeKernel32 fake = new FakeKernel32();
        fake.addDirectory("\\\\?\\UNC\\host\\share\\", "\\\\?\\UNC\\host\\share", 4);
        fake.addDirectory("\\\\?\\UNC\\host\\share\\folder", "\\\\?\\UNC\\host\\share\\folder", 5);
        // the paths of the file system in memory keep their text on every host
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            for (String given : new String[] {"C:\\staged", "C:\\", "\\\\?\\C:\\staged", "\\\\host\\share\\folder",
                    "\\\\host\\share\\"}) {
                try (PinnedDirectory pinned = WindowsPinnedDirectory.open(fake, files.path(given))) {
                    pinned.verifyUnchanged();
                }
            }
            assertThat(fake.opened).isNotEmpty().allMatch(path -> path.startsWith("\\\\?\\"));
            for (String noShare : new String[] {"\\\\host", "\\\\host\\share"}) {
                assertThatThrownBy(() -> openAndFail(fake, files.path(noShare))).isInstanceOf(NoSuchFileException.class);
            }
        }
    }

    private static void assertOpenRefused(FakeKernel32 fake, Path directory, String reason) {
        assertThatThrownBy(() -> openAndFail(fake, directory)).isInstanceOf(FileSystemException.class).hasMessageContaining(reason);
    }

    private static void openAndFail(FakeKernel32 fake, Path directory) throws IOException {
        try (PinnedDirectory opened = WindowsPinnedDirectory.open(fake, directory)) {
            throw new AssertionError("expected open to fail for " + opened.path());
        }
    }

    private static final class Entry {
        int attributes;
        byte[] data;
        int links = 1;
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

        Entry named(int names) {
            links = names;
            return this;
        }
    }

    /** One rename the kernel was asked for: the information class, the flags and the full name of the target. */
    private record Rename(int informationClass, int flags, String target) {
    }

    private static final class HandleState {
        String key;
        final boolean probe;
        int readOffset;
        boolean deleteOnClose;

        HandleState(String key, boolean probe) {
            this.key = key;
            this.probe = probe;
        }
    }

    /** The folder {@code C:\staged} of a volume, with the faults a test asks for. */
    private static final class FakeKernel32 implements WindowsPinnedDirectory.Kernel32 {

        /** The handle of a directory search. */
        private static final long SEARCH = 9;

        private final Map<String, Entry> entries = new HashMap<>();
        private final Map<Long, HandleState> handles = new HashMap<>();
        private final AtomicInteger nextHandle = new AtomicInteger(10);
        private final List<String> opened = new ArrayList<>();
        private final List<Rename> renames = new ArrayList<>();
        private final Map<Integer, Integer> renameErrors = new HashMap<>();
        int lastDirShareMode;
        int lastDirFlags;
        int flushCount;
        int dispositionDeletes;
        int failFlush;
        int failDisposition;
        boolean parentListed;
        boolean failFindClose;
        Predicate<String> failClose = _ -> false;
        @Nullable RuntimeException readFailure;
        @Nullable Runnable beforeRename;
        int partialWriteStep = Integer.MAX_VALUE;
        int writeCount;
        int namesOfANewFile = 1;
        /** The short names of the folders, by their final paths. */
        private final Map<String, String> shortNames = new HashMap<>();
        /** The devices behind the drives. */
        private final Map<String, String> devices = new HashMap<>();
        @Nullable Integer probeFileIndexLow;
        @Nullable Integer probeVolumeSerial;
        @Nullable Integer probeAttributes;
        @Nullable String probeFinalPath;
        /** What GetFinalPathNameByHandleW answers instead of a path, when it is set. */
        @Nullable Integer finalPathAnswer;
        int lastFinalPathCapacity;

        FakeKernel32() {
            addDirectory("\\\\?\\C:\\", "\\\\?\\C:\\", 1);
            addDirectory(STAGED_FINAL, STAGED_FINAL, 3);
        }

        Entry addDirectory(String openedPath, String finalPath, int indexLow) {
            Entry entry = new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_DIRECTORY, new byte[0], 101, 2, indexLow, finalPath);
            entries.put(openedPath, entry);
            return entry;
        }

        void addFile(String name, int names) {
            String path = STAGED_FINAL + "\\" + name;
            entries.put(path, new Entry(WindowsPinnedDirectory.FILE_ATTRIBUTE_NORMAL, new byte[] {1}, 101, 7,
                    nextHandle.getAndIncrement(), path).named(names));
        }

        @Override
        public Pointer CreateFileW(Pointer lpFileName, int dwDesiredAccess, int dwShareMode,
                @Nullable Pointer lpSecurityAttributes, int dwCreationDisposition, int dwFlagsAndAttributes,
                @Nullable Pointer hTemplateFile) {
            assertThat(lpSecurityAttributes).as("the default security").isNull();
            assertThat(hTemplateFile).as("no template").isNull();
            String path = lpFileName.getWideString(0);
            opened.add(path);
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
                        nextHandle.get(), path).named(namesOfANewFile));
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
                    && STAGED_FINAL.equals(path);
            long id = nextHandle.getAndIncrement();
            handles.put(id, new HandleState(path, isProbe));
            return Pointer.createConstant(id);
        }

        @Override
        public int GetFileInformationByHandle(Pointer hFile, Pointer lpFileInformation) {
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
            // BY_HANDLE_FILE_INFORMATION by the offsets that the Windows headers give it
            lpFileInformation.setInt(0, state.probe && probeAttributes != null ? probeAttributes : entry.attributes);
            lpFileInformation.setInt(28, state.probe && probeVolumeSerial != null ? probeVolumeSerial : entry.volumeSerial);
            lpFileInformation.setInt(32, 0);
            lpFileInformation.setInt(36, entry.data.length);
            lpFileInformation.setInt(40, entry.links);
            lpFileInformation.setInt(44, entry.indexHigh);
            lpFileInformation.setInt(48, state.probe && probeFileIndexLow != null ? probeFileIndexLow : entry.indexLow);
            return 1;
        }

        @Override
        public int GetFinalPathNameByHandleW(Pointer hFile, char[] lpszFilePath, int cchFilePath, int dwFlags) {
            assertThat(dwFlags).isEqualTo(WindowsPinnedDirectory.FILE_NAME_NORMALIZED);
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            if (state == null) {
                Native.setLastError(6);
                return 0;
            }
            lastFinalPathCapacity = cchFilePath;
            if (finalPathAnswer != null) {
                if (finalPathAnswer > 0 && finalPathAnswer < cchFilePath) {
                    Arrays.fill(lpszFilePath, 0, finalPathAnswer, 'a');
                }
                return finalPathAnswer;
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
            if (readFailure != null) {
                throw readFailure;
            }
            assertThat(lpOverlapped).as("a synchronous read").isNull();
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            if (state == null) {
                Native.setLastError(6);
                return 0;
            }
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
            assertThat(lpOverlapped).as("a synchronous write").isNull();
            writeCount++;
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            if (state == null) {
                Native.setLastError(6);
                return 0;
            }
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
            assertThat(handles).containsKey(Pointer.nativeValue(hFile));
            if (failFlush != 0) {
                Native.setLastError(failFlush);
                return 0;
            }
            flushCount++;
            return 1;
        }

        @Override
        public int SetFileInformationByHandle(Pointer hFile, int fileInformationClass, Pointer lpFileInformation,
                int dwBufferSize) {
            HandleState state = handles.get(Pointer.nativeValue(hFile));
            int error = switch (fileInformationClass) {
                case WindowsPinnedDirectory.FILE_DISPOSITION_INFO -> dispose(state, lpFileInformation, dwBufferSize);
                case WindowsPinnedDirectory.FILE_END_OF_FILE_INFO -> empty(state, lpFileInformation, dwBufferSize);
                default -> rename(state, fileInformationClass, lpFileInformation, dwBufferSize);
            };
            Native.setLastError(error);
            return error == 0 ? 1 : 0;
        }

        private int empty(HandleState state, Pointer endOfFile, int size) {
            assertThat(size).isEqualTo(8);
            assertThat(endOfFile.getLong(0)).isZero();
            entries.get(state.key).data = new byte[0];
            return 0;
        }

        private int dispose(HandleState state, Pointer disposition, int size) {
            assertThat(size).isEqualTo(1);
            assertThat(disposition.getByte(0)).isEqualTo((byte) 1);
            if (failDisposition == 0) {
                state.deleteOnClose = true;
                dispositionDeletes++;
            }
            return failDisposition;
        }

        /** Reads {@code FILE_RENAME_INFO} by the offsets that the Windows headers give it for this pointer size. */
        private int rename(HandleState state, int informationClass, Pointer information, int size) {
            int nameOffset = Native.POINTER_SIZE == 8 ? 20 : 12;
            int nameBytes = information.getInt(nameOffset - 4);
            assertThat(size).isGreaterThanOrEqualTo(Math.max(nameOffset + nameBytes, Native.POINTER_SIZE == 8 ? 24 : 16));
            assertThat(Pointer.nativeValue(information.getPointer(Native.POINTER_SIZE))).as("no root directory").isZero();
            String target = StandardCharsets.UTF_16LE.decode(information.getByteBuffer(nameOffset, nameBytes)).toString();
            int flags = information.getInt(0);
            renames.add(new Rename(informationClass, flags, target));
            if (beforeRename != null) {
                beforeRename.run();
                beforeRename = null;
            }
            int error = renameErrors.getOrDefault(informationClass, 0);
            if (error != 0) {
                return error;
            }
            if (entries.containsKey(target) && (flags & WindowsPinnedDirectory.FILE_RENAME_FLAG_REPLACE_IF_EXISTS) == 0) {
                return WindowsPinnedDirectory.ERROR_ALREADY_EXISTS;
            }
            Entry entry = entries.remove(state.key);
            entries.put(target, new Entry(entry.attributes, entry.data, entry.volumeSerial, entry.indexHigh, entry.indexLow,
                    target));
            state.key = target;
            return 0;
        }

        @Override
        public Pointer FindFirstFileW(Pointer lpFileName, Pointer lpFindFileData) {
            String path = lpFileName.getWideString(0);
            String shortName = shortNames.get(path);
            if (shortName != null) {
                found(lpFindFileData, path.substring(path.lastIndexOf('\\') + 1));
                byte[] text = (shortName + '\0').getBytes(StandardCharsets.UTF_16LE);
                lpFindFileData.write(564, text, 0, text.length);
                return Pointer.createConstant(SEARCH);
            }
            if (!path.endsWith("\\*")) {
                Native.setLastError(WindowsPinnedDirectory.ERROR_FILE_NOT_FOUND);
                return Pointer.createConstant(-1L);
            }
            assertThat(path).isEqualTo(STAGED_FINAL + "\\*");
            found(lpFindFileData, ".");
            parentListed = false;
            return Pointer.createConstant(SEARCH);
        }

        @Override
        public int FindNextFileW(Pointer hFindFile, Pointer lpFindFileData) {
            assertThat(Pointer.nativeValue(hFindFile)).isEqualTo(SEARCH);
            if (!parentListed) {
                found(lpFindFileData, "..");
                parentListed = true;
                return 1;
            }
            Native.setLastError(WindowsPinnedDirectory.ERROR_NO_MORE_FILES);
            return 0;
        }

        /** Writes the name into {@code WIN32_FIND_DATAW} by the offset that the Windows headers give it. */
        private static void found(Pointer findData, String name) {
            byte[] text = (name + '\0').getBytes(StandardCharsets.UTF_16LE);
            findData.write(44, text, 0, text.length);
        }

        @Override
        public int FindClose(Pointer hFindFile) {
            assertThat(Pointer.nativeValue(hFindFile)).isEqualTo(SEARCH);
            Native.setLastError(6);
            return failFindClose ? 0 : 1;
        }

        @Override
        public int QueryDosDeviceW(Pointer lpDeviceName, char[] lpTargetPath, int ucchMax) {
            String device = devices.get(lpDeviceName.getWideString(0));
            if (device == null) {
                Native.setLastError(WindowsPinnedDirectory.ERROR_FILE_NOT_FOUND);
                return 0;
            }
            assertThat(ucchMax).isEqualTo(lpTargetPath.length);
            // the mapping in force, one that it hides, and the end of the list
            String names = device + "\0\\Device\\Hidden\0\0";
            names.getChars(0, names.length(), lpTargetPath, 0);
            return names.length();
        }

        @Override
        public int CloseHandle(Pointer hObject) {
            HandleState removed = handles.remove(Pointer.nativeValue(hObject));
            if (removed != null && removed.deleteOnClose) {
                entries.remove(removed.key);
            }
            if (removed == null || failClose.test(removed.key)) {
                Native.setLastError(6);
                return 0;
            }
            return 1;
        }
    }
}
