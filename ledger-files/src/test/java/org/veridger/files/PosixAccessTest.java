// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.testing.files.InMemoryFileSystem.Account;
import org.veridger.testing.files.InMemoryFileSystem.Group;
import org.veridger.testing.files.InMemoryFileSystem.Node;
import org.veridger.testing.files.InMemoryFileSystem;

/** The owner, the group and the mode that an installer gives a folder of a host, reads first and puts back; a link is never followed. */
class PosixAccessTest {

    private static final String REF = "org.veridger.files.PosixAccessTest.";
    private static final Account SERVICE = new Account("veridger");
    private static final Group SERVICE_GROUP = new Group("veridger");

    private final InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);

    private Node folder(String name) {
        return files.add(files.path(name), true);
    }

    @Test
    @VeridgerCase(testRef = REF + "giveSetsTheModeAndOnlyTheGivenOwnerAndGroup()")
    @DisplayName("give sets the mode, and the owner and the group only when each is given")
    void giveSetsTheModeAndOnlyTheGivenOwnerAndGroup() throws IOException {
        Node all = folder("/etc/veridger");
        Node modeOnly = folder("/opt/veridger");
        Node groupOnly = folder("/etc/veridger/drivers");
        Node ownerOnly = folder("/var/lib/veridger");

        PosixAccess.give(files.path("/etc/veridger"), FileModes.PRIVATE_DIRECTORY, SERVICE, SERVICE_GROUP);
        PosixAccess.give(files.path("/opt/veridger"), "rwxr-xr-x", null, null);
        PosixAccess.give(files.path("/etc/veridger/drivers"), "rwxr-x---", null, SERVICE_GROUP);
        PosixAccess.give(files.path("/var/lib/veridger"), "rwx------", SERVICE, null);

        assertThat(all.owner).isEqualTo(SERVICE);
        assertThat(all.group).isEqualTo(SERVICE_GROUP);
        assertThat(PosixFilePermissions.toString(all.permissions)).isEqualTo("rwx------");
        assertThat(modeOnly.ownerChanges + modeOnly.groupChanges).isZero();
        assertThat(PosixFilePermissions.toString(modeOnly.permissions)).isEqualTo("rwxr-xr-x");
        assertThat(modeOnly.permissionChanges).isEqualTo(1);
        assertThat(groupOnly.group).isEqualTo(SERVICE_GROUP);
        assertThat(groupOnly.ownerChanges).isZero();
        assertThat(ownerOnly.owner).isEqualTo(SERVICE);
        assertThat(ownerOnly.groupChanges).isZero();
    }

    @Test
    @VeridgerCase(testRef = REF + "giveRefusesASymbolicLink()")
    @DisplayName("give refuses a symbolic link and changes nothing")
    void giveRefusesASymbolicLink() {
        Node node = files.add(files.path("/etc/veridger-link"), false);
        node.link = true;

        assertThatThrownBy(() -> PosixAccess.give(files.path("/etc/veridger-link"), FileModes.PRIVATE_DIRECTORY, SERVICE, SERVICE_GROUP))
                .isInstanceOf(FileSystemException.class).hasMessageContaining("symbolic link");
        assertThat(node.ownerChanges + node.groupChanges + node.permissionChanges).isZero();
    }

    @Test
    @VeridgerCase(testRef = REF + "giveRefusesAMissingPath()")
    @DisplayName("give refuses a path that is not there")
    void giveRefusesAMissingPath() {
        assertThatThrownBy(() -> PosixAccess.give(files.path("/missing"), FileModes.PRIVATE, null, null))
                .isInstanceOf(NoSuchFileException.class);
    }

    @Test
    @VeridgerCase(testRef = REF + "readChangesNothing()")
    @DisplayName("read gives the owner, the group and the mode and changes nothing")
    void readChangesNothing() throws IOException {
        Node node = folder("/etc/veridger");
        node.owner = SERVICE;
        node.group = SERVICE_GROUP;
        node.permissions = PosixFilePermissions.fromString("rwxr-x---");

        assertThat(PosixAccess.read(files.path("/etc/veridger")))
                .isEqualTo(new PosixAccess.State(SERVICE, SERVICE_GROUP, PosixFilePermissions.fromString("rwxr-x---")));
        assertThat(node.ownerChanges + node.groupChanges + node.permissionChanges).isZero();
    }

    @Test
    @DisplayName("give and restore on a file system without POSIX permissions fail with an IOException that says so, as the ACL access does")
    void aFileSystemWithoutPosixPermissionsIsRefused() {
        try (InMemoryFileSystem acl = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            Path folder = acl.path("/folder");
            acl.add(folder, true);
            PosixAccess.State saved = new PosixAccess.State(SERVICE, SERVICE_GROUP, PosixFilePermissions.fromString("rwx------"));

            assertThatThrownBy(() -> PosixAccess.give(folder, FileModes.PRIVATE_DIRECTORY, SERVICE, SERVICE_GROUP))
                    .isExactlyInstanceOf(IOException.class).hasMessageContaining("no POSIX permissions");
            assertThatThrownBy(() -> PosixAccess.restore(folder, saved))
                    .isExactlyInstanceOf(IOException.class).hasMessageContaining("no POSIX permissions");
        }
    }

    @Test
    @VeridgerCase(testRef = REF + "readRefusesSymbolicLinkAndOther()")
    @DisplayName("read refuses a symbolic link and a reparse point")
    void readRefusesSymbolicLinkAndOther() {
        files.add(files.path("/link"), false).link = true;
        files.add(files.path("/other"), false).other = true;

        assertThatThrownBy(() -> PosixAccess.read(files.path("/link"))).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("symbolic link");
        assertThatThrownBy(() -> PosixAccess.read(files.path("/other"))).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("reparse point");
    }

    @Test
    @VeridgerCase(testRef = REF + "restorePutsBackWhatChanged()")
    @DisplayName("restore puts back the owner, the group and the mode that were read, and leaves alone what is as it was")
    void restorePutsBackWhatChanged() throws IOException {
        Node node = folder("/etc/veridger");
        Path path = files.path("/etc/veridger");
        PosixAccess.State saved = PosixAccess.read(path);

        PosixAccess.give(path, FileModes.PRIVATE_DIRECTORY, SERVICE, SERVICE_GROUP);
        PosixAccess.restore(path, saved);
        PosixAccess.restore(path, saved);

        assertThat(PosixAccess.read(path)).isEqualTo(saved);
        assertThat(node.ownerChanges).isEqualTo(2);
        assertThat(node.groupChanges).isEqualTo(2);
    }

    @Test
    @VeridgerCase(testRef = REF + "restoreOfAChangedModeOnly()")
    @DisplayName("restore puts back the mode alone when the owner and the group are as they were")
    void restoreOfAChangedModeOnly() throws IOException {
        Node node = folder("/etc/veridger");
        Path path = files.path("/etc/veridger");
        PosixAccess.State saved = PosixAccess.read(path);
        node.permissions = PosixFilePermissions.fromString("rwx------");

        PosixAccess.restore(path, saved);

        assertThat(node.permissions).isEqualTo(saved.mode());
        assertThat(node.ownerChanges + node.groupChanges).isZero();
    }

    @Test
    @VeridgerCase(testRef = REF + "restoreRefusesASymbolicLink()")
    @DisplayName("restore refuses a path that is a symbolic link now and changes nothing")
    void restoreRefusesASymbolicLink() throws IOException {
        Node node = folder("/etc/veridger");
        Path path = files.path("/etc/veridger");
        PosixAccess.State saved = PosixAccess.read(path);
        node.permissions = PosixFilePermissions.fromString("rwx------");
        node.link = true;
        node.directory = false;

        assertThatThrownBy(() -> PosixAccess.restore(path, saved)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("symbolic link");
        assertThat(node.permissionChanges).isZero();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.HostAccessTest.posixGiveReadRestore(Path)")
    @DisplayName("on a POSIX host give sets the mode, the owner and the group, read finds them, restore puts back what a run changed")
    void onAPosixHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path folder = Files.createDirectory(temp.resolve("folder"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        PosixAccess.State before = PosixAccess.read(folder);
        UserPrincipal owner = Files.getOwner(folder);
        PosixFileAttributes attributes = Files.readAttributes(folder, PosixFileAttributes.class);

        PosixAccess.give(folder, FileModes.PRIVATE_DIRECTORY, owner, attributes.group());
        assertThat(PosixAccess.read(folder)).isEqualTo(new PosixAccess.State(owner, attributes.group(),
                PosixFilePermissions.fromString(FileModes.PRIVATE_DIRECTORY)));
        PosixAccess.restore(folder, before);
        assertThat(PosixAccess.read(folder)).isEqualTo(before);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.HostAccessTest.posixGiveWithoutOwnerOrGroup(Path)")
    @DisplayName("on a POSIX host give with no owner and no group changes the mode alone")
    void modeAloneOnAPosixHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path folder = Files.createDirectory(temp.resolve("folder"));
        PosixAccess.State before = PosixAccess.read(folder);

        PosixAccess.give(folder, "rwxr-x---", null, null);

        assertThat(PosixAccess.read(folder)).isEqualTo(new PosixAccess.State(before.owner(), before.group(),
                PosixFilePermissions.fromString("rwxr-x---")));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.HostAccessTest.posixRefuseALink(Path)")
    @DisplayName("on a POSIX host give and restore refuse a symbolic link and never change what it points at")
    void aLinkOfAPosixHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path target = Files.createDirectory(temp.resolve("target"));
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-xr-x"));
        PosixAccess.State state = PosixAccess.read(target);
        Path link = Files.createSymbolicLink(temp.resolve("link"), target);

        assertThatThrownBy(() -> PosixAccess.give(link, FileModes.PRIVATE_DIRECTORY, null, null)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PosixAccess.restore(link, state)).isInstanceOf(FileSystemException.class);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS))).isEqualTo("rwxr-xr-x");
    }
}
