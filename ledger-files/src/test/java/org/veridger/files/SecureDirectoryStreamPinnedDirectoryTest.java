// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.testing.files.InMemoryFileSystem;

/** The failures of the directory stream boundary, with a stream that fails where a test asks for it, so on every host. */
@VeridgerKind("UNIT")
class SecureDirectoryStreamPinnedDirectoryTest {

    /** The stream of paths as a type of its own, which a proxy can implement. */
    private interface PathStream extends SecureDirectoryStream<Path> {
    }

    /** A stream of the folder with the attributes {@code folder}, in which only the temporary file of a write is there. */
    private static final class FailingStream {

        private final BasicFileAttributes folder;
        private final BasicFileAttributes file;
        private final List<String> calls = new ArrayList<>();
        private Throwable openFailure = new IOException("simulated WRITE failure");
        private boolean closeFails;

        FailingStream(BasicFileAttributes folder, BasicFileAttributes file) {
            this.folder = folder;
            this.file = file;
        }

        SecureDirectoryStream<Path> stream() {
            return (PathStream) Proxy.newProxyInstance(FailingStream.class.getClassLoader(),
                    new Class<?>[] {PathStream.class}, (_, method, args) -> {
                        String called = method.getName();
                        calls.add(called);
                        if ("getFileAttributeView".equals(called)) {
                            return args.length == 1 ? new View(folder)
                                    : new View(args[0].toString().startsWith("..pinned-") ? file : null);
                        } else if ("newByteChannel".equals(called)) {
                            throw openFailure;
                        } else if ("deleteFile".equals(called)) {
                            throw new IOException("simulated DELETE failure");
                        } else if ("close".equals(called) && closeFails) {
                            throw new IOException("simulated CLOSE failure");
                        } else if ("close".equals(called)) {
                            return null;
                        }
                        throw new UnsupportedOperationException(called);
                    });
        }
    }

    /** The view of one entry; no attributes when the entry is not there. */
    private record View(@Nullable BasicFileAttributes attributes) implements BasicFileAttributeView {

        @Override
        public String name() {
            return "basic";
        }

        @Override
        public BasicFileAttributes readAttributes() throws IOException {
            if (attributes == null) {
                throw new NoSuchFileException("child");
            }
            return attributes;
        }

        @Override
        public void setTimes(@Nullable FileTime modified, @Nullable FileTime accessed, @Nullable FileTime created) {
            throw new UnsupportedOperationException("setTimes");
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static InMemoryFileSystem folderAndFile() {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        files.add(files.path("/"), true);
        files.add(files.path("/pinned"), true).fileKey = "pinned";
        files.add(files.path("/file"), false);
        return files;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7237")
    @Test
    @DisplayName("a write that stops with an Error or an I/O failure is told as it is, and the failure to delete the temporary file is "
            + "kept as suppressed")
    void aFailureToCleanUpIsKept() throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            FailingStream failing = new FailingStream(attributes(folder), attributes(files.path("/file")));
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, attributes(folder), failing.stream())) {
                for (Throwable stopped : new Throwable[] {new IOException("disk full"), new LinkageError("broken")}) {
                    failing.openFailure = stopped;
                    assertThatThrownBy(() -> pinned.writeAtomic("target.txt", new byte[] {1})).isSameAs(stopped)
                            .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                                    .containsExactly("simulated DELETE failure"));
                }
            }
            assertThat(failing.calls).filteredOn("close"::equals).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7238")
    @Test
    @DisplayName("a stream that is not the expected folder is closed, and the refusal keeps the failure to close it as suppressed")
    void aRefusedStreamIsClosed() throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            FailingStream failing = new FailingStream(attributes(files.path("/file")), attributes(files.path("/file")));
            failing.closeFails = true;
            assertThatThrownBy(() -> {
                try (PinnedDirectory opened = SecureDirectoryStreamPinnedDirectory.create(folder, attributes(folder), failing.stream())) {
                    throw new AssertionError("expected open to fail for " + opened.path());
                }
            }).isInstanceOf(FileSystemException.class).hasMessageContaining("not a directory")
                    .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                            .containsExactly("simulated CLOSE failure"));
        }
    }

    /** What the open directory tells of a plain file. */
    private record PlainAttributes(Object fileKey, long size) implements BasicFileAttributes {

        @Override
        public FileTime lastModifiedTime() {
            return FileTime.fromMillis(0);
        }

        @Override
        public FileTime lastAccessTime() {
            return FileTime.fromMillis(0);
        }

        @Override
        public FileTime creationTime() {
            return FileTime.fromMillis(0);
        }

        @Override
        public boolean isRegularFile() {
            return true;
        }

        @Override
        public boolean isDirectory() {
            return false;
        }

        @Override
        public boolean isSymbolicLink() {
            return false;
        }

        @Override
        public boolean isOther() {
            return false;
        }
    }

    /** An account and its group. */
    private record Account(String getName) implements GroupPrincipal {
    }

    private static final Account INSTALLER = new Account("root");
    private static final Account SERVICE = new Account("veridger");

    /** An open folder whose entries are known by their keys alone; what is written goes to one real file. */
    private static final class KeyedStream {

        private final BasicFileAttributes folder;
        private final Path content;
        private final Map<String, String> keys = new HashMap<>(Map.of("target.txt", "old"));
        private final List<Set<PosixFilePermission>> permissions = new ArrayList<>();
        private final List<String> access = new ArrayList<>();
        private @Nullable String swappedBeforeMove;
        private boolean posix = true;

        KeyedStream(BasicFileAttributes folder, Path content) {
            this.folder = folder;
            this.content = content;
        }

        void swapNewFile() {
            keys.replaceAll((name, key) -> name.startsWith("..pinned-") ? "another" : key);
        }

        SecureDirectoryStream<Path> stream() {
            return (PathStream) Proxy.newProxyInstance(PathStream.class.getClassLoader(), new Class<?>[] {PathStream.class},
                    (_, method, args) -> answer(method.getName(), args));
        }

        private @Nullable Object answer(String called, Object @Nullable [] args) throws IOException {
            if ("close".equals(called)) {
                return null;
            }
            Object[] given = Objects.requireNonNull(args);
            String name = given[0].toString();
            if ("getFileAttributeView".equals(called) && given.length == 1) {
                return new View(folder);
            } else if ("getFileAttributeView".equals(called) && given[1] == PosixFileAttributeView.class) {
                assertThat(keys).as("the new file gets its mode before it has the name").containsEntry("target.txt", "old");
                return posix ? new ModeView(permissions, access) : null;
            } else if ("getFileAttributeView".equals(called)) {
                String key = keys.get(name);
                return new View(key == null ? null : new PlainAttributes(key, 0));
            } else if ("newByteChannel".equals(called)) {
                keys.put(name, "written");
                return FileChannel.open(content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE);
            } else if ("deleteFile".equals(called)) {
                keys.remove(name);
                return null;
            } else if ("move".equals(called)) {
                String moved = Objects.requireNonNull(keys.remove(name));
                keys.put(given[2].toString(), swappedBeforeMove == null ? moved : swappedBeforeMove);
                return null;
            }
            throw new UnsupportedOperationException(called);
        }
    }

    /** The view of the new file, which keeps the modes it is given. */
    private record ModeView(List<Set<PosixFilePermission>> given, List<String> access) implements PosixFileAttributeView {

        @Override
        public String name() {
            return "posix";
        }

        @Override
        public PosixFileAttributes readAttributes() {
            return (PosixFileAttributes) Proxy.newProxyInstance(ModeView.class.getClassLoader(),
                    new Class<?>[] {PosixFileAttributes.class}, (_, method, _) -> {
                        if ("owner".equals(method.getName()) || "group".equals(method.getName())) {
                            return INSTALLER;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }

        @Override
        public void setPermissions(Set<PosixFilePermission> permissions) {
            given.add(permissions);
            access.add(PosixFilePermissions.toString(permissions));
        }

        @Override
        public void setGroup(GroupPrincipal group) {
            access.add("group " + group.getName());
        }

        @Override
        public UserPrincipal getOwner() {
            throw new UnsupportedOperationException("getOwner");
        }

        @Override
        public void setOwner(UserPrincipal owner) {
            access.add("owner " + owner.getName());
        }

        @Override
        public void setTimes(@Nullable FileTime modified, @Nullable FileTime accessed, @Nullable FileTime created) {
            throw new UnsupportedOperationException("setTimes");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7239")
    @Test
    @DisplayName("a new file gets the name only while its entry is the file that was opened, and the exact mode only where it is asked "
            + "for; one that was swapped is refused, before the rename without a change of the old file")
    void replacesOnlyByTheFileThatWasWritten(@TempDir Path temp) throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            BasicFileAttributes itself = attributes(folder);
            KeyedStream entries = new KeyedStream(itself, temp.resolve("content"));
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, itself, entries.stream())) {
                assertThatThrownBy(() -> pinned.writeAtomic("target.txt", NewFileMode.WORLD_READABLE, out -> {
                    out.write(1);
                    entries.swapNewFile();
                })).isInstanceOf(FileSystemException.class).hasMessageContaining("changed while it was written");
                assertThat(entries.keys).as("the old file stays and the other one is deleted")
                        .containsExactly(Map.entry("target.txt", "old"));
                assertThat(entries.permissions).as("a file of another account is given no mode").isEmpty();

                pinned.writeAtomic("target.txt", NewFileMode.WORLD_READABLE, out -> out.write(new byte[] {1, 2, 3}));
                assertThat(entries.keys).containsExactly(Map.entry("target.txt", "written"));
                assertThat(temp.resolve("content")).hasBinaryContent(new byte[] {1, 2, 3});
                assertThat(entries.permissions).containsExactly(PosixFilePermissions.fromString("rw-r--r--"));

                entries.permissions.clear();
                pinned.writeAtomic("target.txt", NewFileMode.WORLD_READABLE_AS_MASKED, out -> out.write(4));
                pinned.writeAtomic("target.txt", new byte[] {5});
                assertThat(entries.permissions).as("only the mode of the creation").isEmpty();

                entries.swappedBeforeMove = "another";
                assertThatThrownBy(() -> pinned.writeAtomic("target.txt", new byte[] {6}))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("changed while it was written");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7240")
    @Test
    @DisplayName("a file that is swapped while it is moved is told as changed")
    void aFileSwappedWhileItIsMovedIsTold(@TempDir Path temp) throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            BasicFileAttributes itself = attributes(folder);
            KeyedStream entries = new KeyedStream(itself, temp.resolve("content"));
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, itself, entries.stream())) {
                pinned.moveWithin("target.txt", "moved.txt");
                assertThat(entries.keys).containsExactly(Map.entry("moved.txt", "old"));

                entries.swappedBeforeMove = "another";
                assertThatThrownBy(() -> pinned.moveWithin("moved.txt", "target.txt"))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("changed while");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7241")
    @Test
    @DisplayName("a new file gets its owner, its group and then its mode before it has the name, and only what differs is changed; a "
            + "file system without them is refused and the old file stays")
    void givesTheOwnerAndTheGroupBeforeTheName(@TempDir Path temp) throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            BasicFileAttributes itself = attributes(folder);
            KeyedStream entries = new KeyedStream(itself, temp.resolve("content"));
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, itself, entries.stream())) {
                NewFile restored = NewFile.like(new PosixAccess.State(SERVICE, SERVICE, PosixFilePermissions.fromString("rwxr-x---")));
                entries.posix = false;
                assertThatThrownBy(() -> pinned.writeAtomic("target.txt", restored, out -> out.write(1)))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("no POSIX owner and group");
                assertThat(entries.keys).containsExactly(Map.entry("target.txt", "old"));
                entries.posix = true;

                pinned.writeAtomic("target.txt", restored, out -> out.write(1));
                assertThat(entries.access).containsExactly("owner veridger", "group veridger", "rwxr-x---");
                assertThat(entries.keys).containsExactly(Map.entry("target.txt", "written"));

                entries.access.clear();
                entries.keys.put("target.txt", "old");
                pinned.writeAtomic("target.txt", NewFile.of(NewFileMode.GROUP_READABLE).ownedBy(INSTALLER, SERVICE),
                        out -> out.write(1));
                assertThat(entries.access).as("the installer keeps the file").containsExactly("group veridger", "rw-r-----");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7242")
    @Test
    @DisplayName("a file that is swapped while its protection is settled gets no byte of the content")
    void aFileSwappedWhileItIsSettledGetsNoContent(@TempDir Path temp) throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            BasicFileAttributes itself = attributes(folder);
            KeyedStream entries = new KeyedStream(itself, temp.resolve("content"));
            NewFile file = NewFile.of(NewFileMode.PRIVATE).protectedBy(new NewFile.Protection() {
                @Override
                public FileAttribute<?>[] fileAttributes() {
                    return new FileAttribute<?>[0];
                }

                @Override
                public void settle(Path created) {
                    entries.swapNewFile();
                }
            });
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, itself, entries.stream())) {
                assertThatThrownBy(() -> pinned.writeAtomic("target.txt", file, out -> out.write(1)))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("changed while it was written");
            }
            assertThat(temp.resolve("content")).isEmptyFile();
            assertThat(entries.keys).containsExactly(Map.entry("target.txt", "old"));
        }
    }

    /** A stream of {@code folder} whose child has the content of {@code child}, and is {@code before} and then {@code after}. */
    private static SecureDirectoryStream<Path> streamOf(BasicFileAttributes folder, Path child, BasicFileAttributes before,
            BasicFileAttributes after) {
        AtomicBoolean opened = new AtomicBoolean();
        return (PathStream) Proxy.newProxyInstance(PathStream.class.getClassLoader(), new Class<?>[] {PathStream.class},
                (_, method, args) -> {
                    String called = method.getName();
                    if ("getFileAttributeView".equals(called)) {
                        return new View(args.length == 1 ? folder : opened.get() ? after : before);
                    }
                    if ("newByteChannel".equals(called)) {
                        opened.set(true);
                        return Files.newByteChannel(child);
                    }
                    return onlyClosed(called);
                });
    }

    private static @Nullable Object onlyClosed(String called) {
        assertThat(called).as("no other operation is asked for").isEqualTo("close");
        return null;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7243")
    @Test
    @DisplayName("copyTo hands the file of the open directory over in small pieces, refuses one larger than the limit by its size or "
            + "by what is read, and one that was swapped while it was opened")
    void copiesTheFileOfTheOpenDirectory(@TempDir Path temp) throws IOException {
        byte[] content = new byte[100_001];
        new Random(7).nextBytes(content);
        Path child = Files.write(temp.resolve("large.bin"), content);
        PlainAttributes told = new PlainAttributes("file", content.length);
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            BasicFileAttributes itself = attributes(folder);
            List<Integer> pieces = new ArrayList<>();
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, itself,
                    streamOf(itself, child, told, told)); ByteArrayOutputStream copy = new ByteArrayOutputStream() {
                        @Override
                        public synchronized void write(byte[] bytes, int offset, int length) {
                            pieces.add(length);
                            super.write(bytes, offset, length);
                        }
                    }) {
                pinned.copyTo("large.bin", content.length, copy);
                assertThat(copy.toByteArray()).isEqualTo(content);
                assertThat(pieces).hasSizeGreaterThan(1).allMatch(length -> length <= 64 * 1024);
                assertThat(pinned.readAllBytes("large.bin", content.length)).isEqualTo(content);

                copy.reset();
                assertThatThrownBy(() -> pinned.copyTo("large.bin", content.length - 1, copy))
                        .isInstanceOf(FileSystemException.class)
                        .hasMessageContaining("larger than " + (content.length - 1) + " bytes");
                assertThat(copy.size()).as("its size alone refuses it").isZero();
            }
            try (PinnedDirectory grown = SecureDirectoryStreamPinnedDirectory.create(folder, itself,
                    streamOf(itself, child, told, new PlainAttributes("file", 10)))) {
                assertThatThrownBy(() -> grown.copyTo("large.bin", 20_000, OutputStream.nullOutputStream()))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("larger than 20000 bytes");
            }
            try (PinnedDirectory swapped = SecureDirectoryStreamPinnedDirectory.create(folder, itself,
                    streamOf(itself, child, told, new PlainAttributes("another", content.length)))) {
                assertThatThrownBy(() -> swapped.copyTo("large.bin", content.length, OutputStream.nullOutputStream()))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("changed while opening");
            }
        }
    }
}
