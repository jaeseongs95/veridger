// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.files.InMemoryFileSystem.Account;
import org.veridger.files.InMemoryFileSystem.Group;
import org.veridger.files.InMemoryFileSystem.Node;

/**
 * The owner, the group and the mode that an installer gives to a folder of a host and reads first to put back, run on a file system
 * that says it has POSIX permissions ({@link InMemoryFileSystem}), so that they are tested on every host.
 */
class PosixAccessTest {

    private final InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
    private final Account service = new Account("veridger");
    private final Group serviceGroup = new Group("veridger");

    @Test
    @DisplayName("give sets the mode, and the owner and the group only when they are given")
    void giveSetsTheModeAndOnlyTheGivenOwnerAndGroup() throws IOException {
        Path folder = files.path("/etc/veridger");
        Node node = files.add(folder, true);

        PosixAccess.give(folder, FileModes.PRIVATE_DIRECTORY, service, serviceGroup);

        assertThat(node.owner).isEqualTo(service);
        assertThat(node.group).isEqualTo(serviceGroup);
        assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo("rwx------");

        Path other = files.path("/opt/veridger");
        Node untouched = files.add(other, true);
        Account before = (Account) untouched.owner;
        Group groupBefore = (Group) untouched.group;

        PosixAccess.give(other, "rwxr-xr-x", null, null);

        assertThat(untouched.owner).isEqualTo(before);
        assertThat(untouched.group).isEqualTo(groupBefore);
        assertThat(untouched.ownerChanges).isZero();
        assertThat(untouched.groupChanges).isZero();
        assertThat(PosixFilePermissions.toString(untouched.permissions)).isEqualTo("rwxr-xr-x");

        Path groupOnly = files.path("/etc/veridger/drivers");
        Node groupNode = files.add(groupOnly, true);
        PosixAccess.give(groupOnly, "rwxr-x---", null, serviceGroup);
        assertThat(groupNode.group).isEqualTo(serviceGroup);
        assertThat(groupNode.ownerChanges).isZero();
    }

    @Test
    @DisplayName("give refuses a symbolic link and changes nothing")
    void giveRefusesASymbolicLink() {
        Path link = files.path("/etc/veridger-link");
        Node node = files.add(link, false);
        node.link = true;

        assertThatThrownBy(() -> PosixAccess.give(link, FileModes.PRIVATE_DIRECTORY, service, serviceGroup))
                .isInstanceOf(FileSystemException.class).hasMessageContaining("symbolic link");

        assertThat(node.ownerChanges).isZero();
        assertThat(node.groupChanges).isZero();
        assertThat(node.permissionChanges).isZero();
    }

    @Test
    @DisplayName("give refuses a path that is not there")
    void giveRefusesAMissingPath() {
        Path missing = files.path("/missing");

        assertThatThrownBy(() -> PosixAccess.give(missing, FileModes.PRIVATE, null, null))
                .isInstanceOf(NoSuchFileException.class);
    }

    @Test
    @DisplayName("read gives the owner, the group and the mode and changes nothing")
    void readChangesNothing() throws IOException {
        Path folder = files.path("/etc/veridger");
        Node node = files.add(folder, true);
        node.owner = service;
        node.group = serviceGroup;
        node.permissions = PosixFilePermissions.fromString("rwxr-x---");

        PosixAccess.State state = PosixAccess.read(folder);

        assertThat(state.owner()).isEqualTo(service);
        assertThat(state.group()).isEqualTo(serviceGroup);
        assertThat(PosixFilePermissions.toString(state.mode())).isEqualTo("rwxr-x---");
        assertThat(node.ownerChanges + node.groupChanges + node.permissionChanges).isZero();
    }

    @Test
    @DisplayName("restore puts back the owner, the group and the mode that were read, and leaves alone what is as it was")
    void restorePutsBackWhatChanged() throws IOException {
        Path folder = files.path("/etc/veridger");
        Node node = files.add(folder, true);
        PosixAccess.State saved = PosixAccess.read(folder);
        Account originalOwner = (Account) node.owner;

        PosixAccess.give(folder, FileModes.PRIVATE_DIRECTORY, service, serviceGroup);
        PosixAccess.restore(folder, saved);

        assertThat(node.owner).isEqualTo(originalOwner);
        assertThat(node.group).isEqualTo(saved.group());
        assertThat(node.permissions).isEqualTo(saved.mode());
        assertThat(node.ownerChanges).isEqualTo(2);
        assertThat(node.groupChanges).isEqualTo(2);

        int ownerChanges = node.ownerChanges;
        int groupChanges = node.groupChanges;
        PosixAccess.restore(folder, saved);
        assertThat(node.ownerChanges).as("an owner that is as it was is not set again").isEqualTo(ownerChanges);
        assertThat(node.groupChanges).as("a group that is as it was is not set again").isEqualTo(groupChanges);
    }

    @Test
    @DisplayName("restore puts back the mode only when the owner and the group are as they were")
    void restoreOfAChangedModeOnly() throws IOException {
        Path folder = files.path("/etc/veridger");
        Node node = files.add(folder, true);
        PosixAccess.State saved = PosixAccess.read(folder);

        node.permissions = PosixFilePermissions.fromString("rwx------");
        PosixAccess.restore(folder, saved);

        assertThat(node.permissions).isEqualTo(saved.mode());
        assertThat(node.ownerChanges).isZero();
        assertThat(node.groupChanges).isZero();
    }

    @Test
    @DisplayName("restore refuses a path that is a symbolic link now")
    void restoreRefusesASymbolicLink() throws IOException {
        Path folder = files.path("/etc/veridger");
        Node node = files.add(folder, true);
        PosixAccess.State saved = PosixAccess.read(folder);
        node.link = true;
        node.directory = false;

        assertThatThrownBy(() -> PosixAccess.restore(folder, saved)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("symbolic link");
        assertThat(node.permissionChanges).isZero();
    }

    @Test
    @DisplayName("read refuses a symbolic link or non-regular special file")
    void readRefusesSymbolicLinkAndOther() {
        Path link = files.path("/etc/veridger-read-link");
        Node linkNode = files.add(link, false);
        linkNode.link = true;

        assertThatThrownBy(() -> PosixAccess.read(link))
                .isInstanceOf(FileSystemException.class).hasMessageContaining("symbolic link");

        Path other = files.path("/etc/veridger-read-other");
        Node otherNode = files.add(other, false);
        otherNode.other = true;

        assertThatThrownBy(() -> PosixAccess.read(other))
                .isInstanceOf(FileSystemException.class).hasMessageContaining("reparse point");
    }
}
