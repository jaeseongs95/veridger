// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R9-D0091 R9-D0092 (D-0045): the owner, the group, the mode and the ACL of the folders of a host are given, read and put back in
 * this module ({@link PosixAccess}, {@link AclAccess}), on the file system the test runs on (one kind or the other), and a
 * symbolic link is never followed.
 */
class HostAccessTest {

    private static final FileSystem HOST = FileSystems.getDefault();

    @Test
    @DisplayName("R9-D0091 R9-D0092 POSIX: give sets the mode, the owner and the group, read finds them, restore puts back what a run changed")
    void posixGiveReadRestore(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path folder = Files.createDirectory(temp.resolve("folder"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        PosixAccess.State before = PosixAccess.read(folder);
        UserPrincipal owner = Files.getOwner(folder);
        PosixFileAttributes attributes = Files.readAttributes(folder, PosixFileAttributes.class);

        PosixAccess.give(folder, FileModes.PRIVATE_DIRECTORY, owner, attributes.group());
        assertThat(PosixFilePermissions.toString(PosixAccess.read(folder).mode())).isEqualTo(FileModes.PRIVATE_DIRECTORY);
        assertThat(PosixAccess.read(folder).owner()).isEqualTo(owner);
        assertThat(PosixAccess.read(folder).group()).isEqualTo(attributes.group());

        PosixAccess.restore(folder, before);
        assertThat(PosixFilePermissions.toString(PosixAccess.read(folder).mode())).isEqualTo("rwxr-xr-x");
        assertThat(PosixAccess.read(folder)).isEqualTo(before);
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 POSIX: give with no owner and no group changes only the mode")
    void posixGiveWithoutOwnerOrGroup(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path folder = Files.createDirectory(temp.resolve("folder"));
        PosixAccess.State before = PosixAccess.read(folder);

        PosixAccess.give(folder, "rwxr-x---", null, null);

        PosixAccess.State after = PosixAccess.read(folder);
        assertThat(PosixFilePermissions.toString(after.mode())).isEqualTo("rwxr-x---");
        assertThat(after.owner()).isEqualTo(before.owner());
        assertThat(after.group()).isEqualTo(before.group());
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 POSIX: give and restore refuse a symbolic link and never change what it points at")
    void posixRefuseALink(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path target = Files.createDirectory(temp.resolve("target"));
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-xr-x"));
        PosixAccess.State state = PosixAccess.read(target);
        Path link = Files.createSymbolicLink(temp.resolve("link"), target);

        assertThatThrownBy(() -> PosixAccess.give(link, FileModes.PRIVATE_DIRECTORY, null, null))
                .isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PosixAccess.restore(link, state)).isInstanceOf(FileSystemException.class);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS)))
                .isEqualTo("rwxr-xr-x");
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 ACL: set replaces the ACL, read finds the entries that were set, restore puts the first ACL back and does not touch an ACL that is as it was")
    void aclSetReadRestore(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.ACL, "ACLs exist on a file system with ACLs only");
        Path folder = Files.createDirectory(temp.resolve("folder"));
        List<AclEntry> before = AclAccess.read(folder);
        UserPrincipal owner = Files.getOwner(folder);

        AclAccess.set(folder, ServicePrincipalAcl.ownerOnly(owner, true));
        assertThat(new FileProtection.Acl(owner).openExposure(folder)).isEmpty();
        assertThat(AclAccess.read(folder)).isNotEmpty().allSatisfy(entry -> assertThat(entry.principal()).isEqualTo(owner));

        AclAccess.restore(folder, before);
        assertThat(AclAccess.read(folder)).isEqualTo(before);

        // an ACL that is as it was is left alone: restoring it again changes nothing and fails nothing
        AclAccess.restore(folder, before);
        assertThat(AclAccess.read(folder)).isEqualTo(before);
    }

    @Test
    @DisplayName("ACL: read, set, and restore refuse directory junctions without changing the target")
    void aclRefusesDirectoryJunction(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.ACL, "ACLs exist on a file system with ACLs only");
        Path target = Files.createDirectory(temp.resolve("real-folder"));
        List<AclEntry> before = AclAccess.read(target);
        UserPrincipal owner = Files.getOwner(target);
        Path junction = temp.resolve("junction-folder");
        DirectoryLinks.createDirectoryLink(junction, target);
        try {
            assertThatThrownBy(() -> AclAccess.read(junction)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> AclAccess.set(junction, ServicePrincipalAcl.ownerOnly(owner, true)))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> AclAccess.restore(junction, before)).isInstanceOf(FileSystemException.class);
            assertThat(AclAccess.read(target)).isEqualTo(before);
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 ACL: reading the ACL of a path on a file system without ACLs is an IOException, not a null view")
    void aclReadWithoutAclsIsRefused(@TempDir Path temp) {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.ACL, "this host has ACLs");

        assertThatThrownBy(() -> AclAccess.read(temp)).isInstanceOf(IOException.class).hasMessageContaining("no ACLs");
    }
}
