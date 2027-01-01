// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.InMemoryFileSystem.Node;
import org.veridger.testing.files.InMemoryFileSystem;

/** The modes of the files of the product: given where there are POSIX permissions, the read-only flag where there is only DOS. */
@VeridgerKind("UNIT")
class FileModesTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2342")
    @DisplayName("the modes are the ones the product uses: private, private folder, read-only, group-readable, world-readable")
    void theModesAreTheOnesTheProductUsed() {
        assertThat(FileModes.PRIVATE).isEqualTo("rw-------");
        assertThat(FileModes.PRIVATE_DIRECTORY).isEqualTo("rwx------");
        assertThat(FileModes.PRIVATE_READ_ONLY).isEqualTo("r--------");
        assertThat(FileModes.GROUP_READABLE).isEqualTo("rw-r-----");
        assertThat(FileModes.WORLD_READABLE).isEqualTo("rw-r--r--");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2344")
    @DisplayName("a path is made with its mode from its first moment on a POSIX file system or volume, and with no attribute (the "
            + "protection of its folder) where there are ACLs or neither")
    void creationFollowsTheKind() throws IOException {
        try (InMemoryFileSystem linuxFs = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(FileSystemWithViews.LINUX);
                InMemoryFileSystem windowsFs = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withStoreViews(FileSystemWithViews.WINDOWS);
                InMemoryFileSystem neitherFs = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withStoreViews(FileSystemWithViews.NEITHER);
                InMemoryFileSystem aclFs = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withStoreViews(InMemoryFileSystem.ACL);
                InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            FileAttribute<?>[] linux = FileModes.creation(folderIn(linuxFs), FileModes.PRIVATE);
            Path posixFolder = folderIn(posix);

            assertThat(linux).singleElement().satisfies(attribute -> {
                assertThat(attribute.name()).isEqualTo("posix:permissions");
                assertThat(attribute.value()).isEqualTo(PosixFilePermissions.fromString("rw-------"));
            });
            assertThat(FileModes.creation(folderIn(windowsFs), FileModes.PRIVATE)).isEmpty();
            assertThat(FileModes.creation(folderIn(neitherFs), FileModes.PRIVATE)).isEmpty();
            assertThat(FileModes.creation(posixFolder.resolve("new"), FileModes.PRIVATE_DIRECTORY)).singleElement()
                    .satisfies(attribute -> assertThat(attribute.value()).isEqualTo(PosixFilePermissions.fromString("rwx------")));
            assertThat(FileModes.creation(folderIn(aclFs).resolve("x"), FileModes.PRIVATE)).isEmpty();
        }
    }

    private static Path folderIn(InMemoryFileSystem files) {
        Path folder = files.path("/folder");
        files.add(folder, true);
        return folder;
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2289")
    @DisplayName("apply gives an existing file of a POSIX file system its mode, from a string and from a set")
    void applyGivesTheMode() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            Path file = files.path("/etc/veridger/settings");
            Node node = files.add(file, false);

            FileModes.apply(file, FileModes.GROUP_READABLE);
            assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo("rw-r-----");
            FileModes.apply(file, Set.of(PosixFilePermission.OWNER_READ));
            assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo("r--------");
            assertThat(node.permissionChanges).isEqualTo(2);
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2340")
    @DisplayName("apply on the file system of the host gives the mode where there are modes and leaves the file as it was elsewhere")
    void applyOnTheHost(@TempDir Path temp) throws IOException {
        Path file = Files.createFile(temp.resolve("registration"));

        FileModes.apply(file, FileModes.GROUP_READABLE);

        if (FilesFixtures.hostKind() == FileKind.POSIX) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-r-----");
        } else {
            assertThat(file).isRegularFile().isEmptyFile();
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2290")
    @DisplayName("makeReadOnly gives r-------- and makeWritable rw------- where there are modes, and the DOS flag is not touched")
    void readOnlyAndWritableByMode() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            Path file = files.path("/var/lib/veridger/attachment");
            Node node = files.add(file, false);

            FileModes.makeReadOnly(file);
            assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo(FileModes.PRIVATE_READ_ONLY);
            FileModes.makeWritable(file);
            assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo(FileModes.PRIVATE);
            assertThat(node.readOnly).isFalse();
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2288")
    @DisplayName("makeReadOnly and makeWritable set and clear the read-only flag where there is the DOS view and no mode")
    void readOnlyAndWritableByTheDosFlag() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY)) {
            Path file = files.path("C:/attachments/one");
            Node node = files.add(file, false);

            FileModes.makeReadOnly(file);
            assertThat(node.readOnly).isTrue();
            FileModes.makeWritable(file);
            assertThat(node.readOnly).isFalse();
            assertThat(node.permissionChanges).isZero();
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2341")
    @DisplayName("a file of the host is made read-only and writable again: the mode where there are modes, else the read-only flag")
    void readOnlyAndWritableOnTheHost(@TempDir Path temp) throws IOException {
        Path file = Files.createFile(temp.resolve("attachment"));

        FileModes.makeReadOnly(file);
        assertThat(readOnly(file)).isTrue();
        FileModes.makeWritable(file);
        assertThat(readOnly(file)).isFalse();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2300")
    @DisplayName("apply, makeReadOnly and makeWritable refuse a symbolic link or a reparse point and change nothing")
    void aLinkIsRefused() {
        try (InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
                InMemoryFileSystem dos = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY)) {
            Path link = posix.path("/etc/link");
            Node linkNode = posix.add(link, false);
            linkNode.link = true;
            Path other = posix.path("/other");
            Node otherNode = posix.add(other, true);
            otherNode.other = true;
            Path junction = dos.path("C:/junction");
            Node junctionNode = dos.add(junction, true);
            junctionNode.other = true;

            for (Path refused : new Path[] {link, other}) {
                assertThatThrownBy(() -> FileModes.apply(refused, FileModes.PRIVATE)).isInstanceOf(FileSystemException.class);
                assertThatThrownBy(() -> FileModes.apply(refused, Set.of(PosixFilePermission.OWNER_READ)))
                        .isInstanceOf(FileSystemException.class);
            }
            for (Path refused : new Path[] {link, other, junction}) {
                assertThatThrownBy(() -> FileModes.makeReadOnly(refused)).isInstanceOf(FileSystemException.class);
                assertThatThrownBy(() -> FileModes.makeWritable(refused)).isInstanceOf(FileSystemException.class);
            }
            assertThat(linkNode.permissionChanges + otherNode.permissionChanges).isZero();
            assertThat(junctionNode.readOnly).isFalse();
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8888")
    @DisplayName("a folder that was held while it was open gets its private mode again when it lets nobody in, and a link and a "
            + "file are not held")
    void aClosedFolderIsReopened(@TempDir Path temp) throws IOException {
        Path folder = Files.createDirectory(temp.resolve("closed"));
        boolean modes = FilesFixtures.hostKind() == FileKind.POSIX;

        try (HeldFolder held = HeldFolder.open(folder)) {
            if (modes) {
                Files.setPosixFilePermissions(folder, Set.of());
            }
            held.makePrivate();
        }

        if (modes) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder))).isEqualTo(FileModes.PRIVATE_DIRECTORY);
        }
        Path file = Files.createFile(temp.resolve("file"));
        Path link = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, folder);
        for (Path refused : new Path[] {file, link}) {
            assertThatThrownBy(() -> HeldFolder.open(refused).close()).isInstanceOf(FileSystemException.class);
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2295")
    @DisplayName("nothing is changed where the file system has neither modes nor the DOS flag, or does not hand out the view it lists")
    void nothingWhereTheViewIsMissing() throws IOException {
        try (InMemoryFileSystem neither = new InMemoryFileSystem(FileSystemWithViews.NEITHER);
                InMemoryFileSystem noDos = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY).withoutView("dos");
                InMemoryFileSystem noPosix = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withoutView("posix")) {
            Path plain = neither.path("/plain");
            Node plainNode = neither.add(plain, false);
            Path dosFile = noDos.path("C:/one");
            Node dosNode = noDos.add(dosFile, false);
            Path posixFile = noPosix.path("/one");
            Node posixNode = noPosix.add(posixFile, false);

            FileModes.makeReadOnly(plain);
            FileModes.apply(plain, FileModes.PRIVATE);
            FileModes.makeReadOnly(dosFile);
            FileModes.apply(posixFile, FileModes.PRIVATE);
            FileModes.makeReadOnly(posixFile);

            assertThat(plainNode.readOnly).isFalse();
            assertThat(plainNode.permissionChanges).isZero();
            assertThat(dosNode.readOnly).isFalse();
            assertThat(posixNode.permissionChanges).isZero();
        }
    }

    private static boolean readOnly(Path file) throws IOException {
        if (FilesFixtures.hostKind() == FileKind.POSIX) {
            return FileModes.PRIVATE_READ_ONLY.equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
        return (Boolean) Files.getAttribute(file, "dos:readonly");
    }
}
