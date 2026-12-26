// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.jna.Native;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;

/**
 * Verifies {@link PinnedDirectory} on the real file system of the host: directory links (symbolic links where permitted,
 * otherwise NTFS directory junctions) are refused without following or deleting the link or its target, and the Win32 boundary
 * refuses hard links, renames by handle and works on paths of any length.
 */
@VeridgerKind("CLI")
class PinnedDirectoryLinkTest {

    private static final String WIN32_ONLY = "this host has no Win32 boundary";

    /** The real kernel; {@code fails} is asked before each call of {@code function}, which is made and then told as failed. */
    private static WindowsPinnedDirectory.Kernel32 kernel(String function, BooleanSupplier fails) {
        WindowsPinnedDirectory.Kernel32 real = Native.load("kernel32", WindowsPinnedDirectory.Kernel32.class);
        return (WindowsPinnedDirectory.Kernel32) Proxy.newProxyInstance(PinnedDirectoryLinkTest.class.getClassLoader(),
                new Class<?>[] {WindowsPinnedDirectory.Kernel32.class}, (_, method, args) -> {
                    boolean told = function.equals(method.getName()) && fails.getAsBoolean();
                    try {
                        Object result = method.invoke(real, args);
                        if (told) {
                            Native.setLastError(6);
                            return 0;
                        }
                        return result;
                    } catch (InvocationTargetException failed) {
                        throw failed.getCause();
                    }
                });
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1576")
    @Test
    @DisplayName("a real hard link is refused as the source, the target and the file to read or delete, and the other name keeps its "
            + "content; once the other name is gone the file is plain again")
    void hardLinksAreRefused(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(WindowsPinnedDirectory.isSupported(), WIN32_ONLY);
        Path outside = Files.writeString(temp.resolve("outside.txt"), "keep");
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Files.createLink(root.resolve("linked.txt"), outside);

        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            pinned.writeAtomic("plain.txt", bytes("data"));
            for (ThrowingCallable refused : new ThrowingCallable[] {() -> pinned.readAllBytes("linked.txt", 64),
                    () -> pinned.isRegularFile("linked.txt"), () -> pinned.writeAtomic("linked.txt", bytes("changed")),
                    () -> pinned.moveWithin("linked.txt", "moved.txt"), () -> pinned.moveWithin("plain.txt", "linked.txt"),
                    () -> pinned.deleteIfExists("linked.txt")}) {
                assertThatThrownBy(refused).isInstanceOf(FileSystemException.class).hasMessageContaining("hard link");
            }
            assertThat(pinned.listNames()).containsExactly("linked.txt", "plain.txt");
            assertThat(outside).hasContent("keep");

            Files.delete(outside);
            pinned.moveWithin("plain.txt", "linked.txt");
            assertThat(pinned.readAllBytes("linked.txt", 64)).isEqualTo(bytes("data"));
            assertThat(pinned.listNames()).containsExactly("linked.txt");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1679")
    @Test
    @DisplayName("a path that is given up is deleted in its own folder only: when a link to another folder has taken the place of a "
            + "folder above it, the call fails and the entry of the same name behind the link stays")
    void aPathIsGivenUpInItsOwnFolderOnly(@TempDir Path temp) throws IOException {
        Path root = temp.toRealPath();
        Path folder = Files.createDirectories(root.resolve("above").resolve("folder"));
        Path file = Files.writeString(folder.resolve("work.tmp"), "mine");
        Path empty = Files.createDirectory(folder.resolve("work"));
        Path outside = Files.createDirectories(root.resolve("outside").resolve("folder"));
        Path foreignFile = Files.writeString(outside.resolve("work.tmp"), "foreign");
        Path foreignFolder = Files.createDirectory(outside.resolve("work"));
        Path aside = Files.move(root.resolve("above"), root.resolve("aside"));
        DirectoryLinks.createDirectoryLink(root.resolve("above"), root.resolve("outside"));

        for (Path given : new Path[] {file, empty}) {
            assertThatThrownBy(() -> PinnedDirectory.discard(given)).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("symbolic link or reparse point");
        }
        assertThat(foreignFile).hasContent("foreign");
        assertThat(foreignFolder).isDirectory();

        for (String name : new String[] {"work.tmp", "work", "work"}) {
            PinnedDirectory.discard(aside.resolve("folder").resolve(name));
        }
        assertThat(aside.resolve("folder")).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1680")
    @Test
    @DisplayName("a folder that is given up while it holds an entry is not deleted, and the failure says that it is not empty")
    void aFolderWithAnEntryIsNotGivenUp(@TempDir Path temp) throws IOException {
        Path folder = Files.createDirectory(temp.toRealPath().resolve("work"));
        Path held = Files.createFile(folder.resolve("held"));

        assertThatThrownBy(() -> PinnedDirectory.discard(folder)).isInstanceOf(DirectoryNotEmptyException.class);
        assertThat(held).exists();
    }

    /** Makes a link; a proxy of the kernel can only pass an unchecked failure on. */
    private interface LinkMaker {

        void make() throws IOException;

        default void makeUnchecked() {
            try {
                make();
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            }
        }
    }

    /** A folder outside the pinned one, with a file that no operation may change. */
    private record Outside(Path folder, Path secret) {

        static Outside in(Path temp) throws IOException {
            Path folder = Files.createDirectory(temp.resolve("outside"));
            return new Outside(folder, Files.writeString(folder.resolve("secret.txt"), "keep"));
        }

        /** A junction to the folder and a second name of the file, each made at {@code target}. */
        List<LinkMaker> linksAt(Path target) {
            return List.of(() -> DirectoryLinks.createDirectoryLink(target, folder), () -> Files.createLink(target, secret));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1577")
    @Test
    @DisplayName("a junction or a hard link that takes the name of the target right before the rename is refused: it stays, what it "
            + "names is unchanged, and no temporary file is left")
    void aTargetThatAppearsBeforeTheRenameIsRefused(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(WindowsPinnedDirectory.isSupported(), WIN32_ONLY);
        Outside outside = Outside.in(temp);
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path target = root.resolve("target.txt");

        for (LinkMaker maker : outside.linksAt(target)) {
            BooleanSupplier linkFirst = () -> {
                if (!Files.exists(target)) {
                    maker.makeUnchecked();
                }
                return false;
            };
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(kernel("SetFileInformationByHandle", linkFirst), root)) {
                assertThatThrownBy(() -> pinned.writeAtomic("target.txt", bytes("changed"))).isInstanceOf(FileSystemException.class)
                        .hasMessageContaining("link");
                assertThat(pinned.listNames()).containsExactly("target.txt");
            }
            assertThat(outside.secret()).hasContent("keep");
            Files.delete(target);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1578")
    @Test
    @DisplayName("a protected file that gets a hard link before its first byte is refused before the content is asked for; one that "
            + "gets it while it is written leaves nothing in the other name, and nobody can read it meanwhile")
    void aLinkToANewFileKeepsNoContent(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(WindowsPinnedDirectory.isSupported(), WIN32_ONLY);
        Path root = Files.createDirectory(temp.resolve("pinned"));
        NewFile secret = NewFile.ownerOnly(root);
        NewFile.Protection own = Objects.requireNonNull(secret.protection());
        Path early = temp.resolve("early.txt");
        NewFile linkedEarly = secret.protectedBy(new NewFile.Protection() {
            @Override
            public FileAttribute<?>[] fileAttributes() {
                return own.fileAttributes();
            }

            @Override
            public void settle(Path created) throws IOException {
                own.settle(created);
                Files.createLink(early, created);
            }
        });
        Path late = temp.resolve("late.txt");
        AtomicBoolean asked = new AtomicBoolean();
        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            assertThatThrownBy(() -> pinned.writeAtomic("secret.txt", linkedEarly, _ -> asked.set(true)))
                    .isInstanceOf(FileSystemException.class).hasMessageContaining("hard link");
            assertThat(asked).isFalse();
            assertThat(early).isEmptyFile();

            assertThatThrownBy(() -> pinned.writeAtomic("secret.txt", secret, out -> {
                out.write(bytes("secret"));
                Files.createLink(late, root.resolve(pinned.listNames().getFirst()));
                assertThatThrownBy(() -> Files.readAllBytes(late)).isInstanceOf(FileSystemException.class);
            })).isInstanceOf(FileSystemException.class).hasMessageContaining("hard link");
            assertThat(late).isEmptyFile();
            assertThat(pinned.listNames()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1579")
    @Test
    @DisplayName("a target that is swapped for a junction or a hard link right before it is replaced is never followed: what the "
            + "link leads to is unchanged")
    void aSwappedTargetIsNeverFollowed(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(WindowsPinnedDirectory.isSupported(), WIN32_ONLY);
        Outside outside = Outside.in(temp);
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path target = root.resolve("target.txt");
        for (LinkMaker maker : outside.linksAt(target)) {
            Files.writeString(target, "old");
            LinkMaker swap = () -> {
                Files.delete(target);
                maker.make();
            };
            AtomicBoolean swapped = new AtomicBoolean();
            BooleanSupplier swapFirst = () -> {
                if (swapped.compareAndSet(false, true)) {
                    swap.makeUnchecked();
                }
                return false;
            };
            try (PinnedDirectory pinned = WindowsPinnedDirectory.open(kernel("SetFileInformationByHandle", swapFirst), root)) {
                pinned.writeAtomic("target.txt", bytes("new"));
                assertThat(pinned.listNames()).containsExactly("target.txt");
            }
            assertThat(swapped).isTrue();
            assertThat(target).hasContent("new");
            assertThat(outside.secret()).hasContent("keep");
            Files.delete(target);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1580")
    @Test
    @DisplayName("a file that is moved cannot be deleted or renamed by anybody else until it has its new name")
    void aFileThatIsMovedIsHeld(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(WindowsPinnedDirectory.isSupported(), WIN32_ONLY);
        Path source = Files.writeString(temp.resolve("source.txt"), "data");
        BooleanSupplier deleteFirst = () -> {
            assertThatThrownBy(() -> Files.delete(source)).isInstanceOf(FileSystemException.class);
            return false;
        };
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(kernel("SetFileInformationByHandle", deleteFirst), temp)) {
            pinned.moveWithin("source.txt", "moved.txt");
            assertThat(pinned.listNames()).containsExactly("moved.txt");
        }
        assertThat(temp.resolve("moved.txt")).hasContent("data");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1581")
    @Test
    @DisplayName("a file that a reader has open is replaced, and the reader keeps the content it opened")
    void anOpenTargetIsReplaced(@TempDir Path temp) throws IOException {
        try (PinnedDirectory pinned = PinnedDirectory.open(temp)) {
            pinned.writeAtomic("target.txt", bytes("old"));
            try (InputStream reader = Files.newInputStream(temp.resolve("target.txt"))) {
                pinned.writeAtomic("target.txt", bytes("new"));
                assertThat(reader.readAllBytes()).isEqualTo(bytes("old"));
            }
            assertThat(pinned.readAllBytes("target.txt", 64)).isEqualTo(bytes("new"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1582")
    @Test
    @DisplayName("every operation works in a folder whose path is longer than 260 characters, and a link above it is still refused")
    void longPathsWork(@TempDir Path temp) throws IOException {
        String name = "folder-with-a-long-name-0123456789";
        Path below = Path.of(name, name, name, name, name, name, name, name, name);
        Path deep = Files.createDirectories(temp.resolve("first").resolve(below));
        Files.createDirectory(deep.resolve("child"));
        DirectoryLinks.createDirectoryLink(temp.resolve("link"), temp.resolve("first"));

        PathGuards.requirePlainDirectories(deep, true);
        try (PinnedDirectory pinned = PinnedDirectory.open(deep)) {
            assertThat(pinned.path().toString()).hasSizeGreaterThan(300).isEqualTo(deep.toAbsolutePath().toString());
            pinned.writeAtomic("a.txt", bytes("data"));
            pinned.writeAtomic("a.txt", bytes("more"));
            pinned.moveWithin("a.txt", "b.txt");
            assertThat(pinned.readAllBytes("b.txt", 64)).isEqualTo(bytes("more"));
            assertThat(pinned.isDirectory("child")).isTrue();
            try (PinnedDirectory child = pinned.openDirectory("child")) {
                child.writeAtomic("c.txt", bytes("inner"));
                child.verifyUnchanged();
                child.deleteIfExists("c.txt");
                assertThat(child.listNames()).isEmpty();
            }
            pinned.deleteIfExists("b.txt");
            assertThat(pinned.listNames()).containsExactly("child");
        }
        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(temp.resolve("link").resolve(below))) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(FileSystemException.class).hasMessageContaining("link");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1583")
    @Test
    @DisplayName("on the real kernel, a handle that fails to close is told, and the pinned directory can be used further")
    void aFailureToCloseIsTold(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(WindowsPinnedDirectory.isSupported(), WIN32_ONLY);
        boolean[] failing = {false};
        try (PinnedDirectory pinned = WindowsPinnedDirectory.open(kernel("CloseHandle", () -> failing[0]), temp)) {
            pinned.writeAtomic("a.txt", bytes("data"));
            failing[0] = true;
            assertThatThrownBy(pinned::verifyUnchanged).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("CloseHandle failed with error 6");
            failing[0] = false;
            assertThat(pinned.readAllBytes("a.txt", 64)).isEqualTo(bytes("data"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1584")
    @Test
    @DisplayName("open rejects a directory link and a directory beneath an ancestor link")
    void openRejectsLinksAndAncestorLinks(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-root"));
        Path nested = Files.createDirectory(target.resolve("nested"));
        Path link = temp.resolve("linked-root");
        DirectoryLinks.createDirectoryLink(link, target);

        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(link)) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(link.resolve("nested"))) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(FileSystemException.class);
        assertThat(Files.isDirectory(nested)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1585")
    @Test
    @DisplayName("every child operation refuses a child directory link and leaves the target untouched")
    void childOperationsRefuseDirectoryLinks(@TempDir Path temp) throws IOException {
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path sentinel = Files.writeString(outside.resolve("secret.txt"), "keep");
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path childLink = root.resolve("escape");
        DirectoryLinks.createDirectoryLink(childLink, outside);

        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            pinned.writeAtomic("plain.txt", "data".getBytes(StandardCharsets.UTF_8));

            assertThat(pinned.isDirectory("escape")).isFalse();
            assertThat(pinned.isRegularFile("escape")).isFalse();
            assertThat(pinned.listNames()).containsExactly("escape", "plain.txt");

            assertThatThrownBy(() -> pinned.openDirectory("escape")).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.readAllBytes("escape", 1024)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.copyTo("escape", 1024, OutputStream.nullOutputStream()))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.writeAtomic("escape", new byte[] {1}))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("escape", "moved.txt"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("plain.txt", "escape"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.deleteIfExists("escape")).isInstanceOf(FileSystemException.class);

            assertThat(Files.readString(sentinel, StandardCharsets.UTF_8)).isEqualTo("keep");
            assertThat(Files.exists(childLink)).isTrue();
            assertThat(pinned.readAllBytes("plain.txt", 16)).isEqualTo("data".getBytes(StandardCharsets.UTF_8));
        }
    }
}
