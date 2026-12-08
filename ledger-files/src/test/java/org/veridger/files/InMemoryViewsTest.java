// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.files.InMemoryFileSystem.Account;
import org.veridger.files.InMemoryFileSystem.Node;

/**
 * The modes, the protection, the private folder and the ACL access of this module on a file system that says which views it has
 * ({@link InMemoryFileSystem}): the POSIX, DOS and ACL branches are all run on every host, and what they change is read back.
 */
class InMemoryViewsTest {

    private static final Account OWNER = new Account("owner");
    private static final Account OTHER = new Account("other");

    private static AclEntry allow(UserPrincipal who, Set<AclEntryPermission> permissions) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(permissions).build();
    }

    // --- FileModes ---

    @Test
    @DisplayName("apply gives an existing file its mode on a POSIX file system, from a string and from a set")
    void applyGivesTheMode() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path file = files.path("/etc/veridger/settings");
        Node node = files.add(file, false);

        FileModes.apply(file, FileModes.GROUP_READABLE);
        assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo("rw-r-----");

        FileModes.apply(file, Set.of(PosixFilePermission.OWNER_READ));
        assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo("r--------");
        assertThat(node.permissionChanges).isEqualTo(2);
    }

    @Test
    @DisplayName("apply, makeReadOnly and makeWritable refuse a symbolic link on a POSIX file system and change nothing")
    void aLinkIsRefused() {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path link = files.path("/etc/link");
        Node node = files.add(link, false);
        node.link = true;

        assertThatThrownBy(() -> FileModes.apply(link, FileModes.PRIVATE)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> FileModes.makeReadOnly(link)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> FileModes.makeWritable(link)).isInstanceOf(FileSystemException.class);
        assertThat(node.permissionChanges).isZero();
    }

    @Test
    @DisplayName("makeReadOnly gives r-------- and makeWritable rw------- where there are modes")
    void readOnlyAndWritableByMode() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path file = files.path("/var/lib/veridger/attachment");
        Node node = files.add(file, false);

        FileModes.makeReadOnly(file);
        assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo(FileModes.PRIVATE_READ_ONLY);
        FileModes.makeWritable(file);
        assertThat(PosixFilePermissions.toString(node.permissions)).isEqualTo(FileModes.PRIVATE);
        assertThat(node.readOnly).as("the DOS flag is not the way of a file system with modes").isFalse();
    }

    @Test
    @DisplayName("makeReadOnly and makeWritable set and clear the read-only flag where there is the DOS view and no mode")
    void readOnlyAndWritableByTheDosFlag() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY);
        Path file = files.path("C:/attachments/one");
        Node node = files.add(file, false);

        FileModes.makeReadOnly(file);
        assertThat(node.readOnly).isTrue();
        FileModes.makeWritable(file);
        assertThat(node.readOnly).isFalse();
        assertThat(node.permissionChanges).isZero();
    }

    @Test
    @DisplayName("nothing is changed where the file system has neither modes nor the DOS flag, or does not hand out the view it lists")
    void nothingWhereTheViewIsMissing() throws IOException {
        InMemoryFileSystem neither = new InMemoryFileSystem(Set.of("basic"));
        Path plain = neither.path("/plain");
        Node plainNode = neither.add(plain, false);
        FileModes.makeReadOnly(plain);
        FileModes.apply(plain, FileModes.PRIVATE);
        assertThat(plainNode.readOnly).isFalse();
        assertThat(plainNode.permissionChanges).isZero();

        InMemoryFileSystem noDos = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY).withoutView("dos");
        Path file = noDos.path("C:/one");
        Node dosNode = noDos.add(file, false);
        FileModes.makeReadOnly(file);
        assertThat(dosNode.readOnly).isFalse();

        InMemoryFileSystem noPosix = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withoutView("posix");
        Path other = noPosix.path("/one");
        Node posixNode = noPosix.add(other, false);
        FileModes.apply(other, FileModes.PRIVATE);
        FileModes.makeReadOnly(other);
        assertThat(posixNode.permissionChanges).isZero();
    }

    // --- FileProtection.Posix ---

    @Test
    @DisplayName("the POSIX protection creates directories rwx------ and files rw-------")
    void posixCreationAttributes() {
        FileProtection posix = new FileProtection.Posix();

        FileAttribute<?>[] directory = posix.directoryAttributes();
        FileAttribute<?>[] file = posix.fileAttributes();

        assertThat(directory).hasSize(1);
        assertThat(directory[0].name()).isEqualTo("posix:permissions");
        assertThat(directory[0].value()).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(file).hasSize(1);
        assertThat(file[0].value()).isEqualTo(PosixFilePermissions.fromString("rw-------"));
    }

    @Test
    @DisplayName("the POSIX protection reports the mode when group or other can reach the path, and nothing when only the owner can")
    void posixExposure() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        FileProtection posix = new FileProtection.Posix();
        Path closed = files.path("/closed");
        files.add(closed, false).permissions = PosixFilePermissions.fromString("rw-------");
        Path group = files.path("/group");
        files.add(group, false).permissions = PosixFilePermissions.fromString("rw-r-----");
        Path world = files.path("/world");
        files.add(world, true).permissions = PosixFilePermissions.fromString("rwx---r-x");

        assertThat(posix.openExposure(closed)).isEmpty();
        assertThat(posix.openExposure(group)).contains(new FileProtection.Exposure.PosixMode("rw-r-----"));
        assertThat(posix.openExposure(world)).contains(new FileProtection.Exposure.PosixMode("rwx---r-x"));
        assertThat(posix.settle(world, true)).as("settling a POSIX path is its inspection")
                .contains(new FileProtection.Exposure.PosixMode("rwx---r-x"));
    }

    // --- FileProtection.Acl ---

    @Test
    @DisplayName("the ACL protection reports an empty ACL, an ALLOW entry of another account that grants more than metadata, and nothing for the owner, a harmless entry or a DENY entry")
    void aclExposure() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER);
        Path empty = files.path("/empty");
        files.add(empty, false);
        Path ownerOnly = files.path("/owner-only");
        files.add(ownerOnly, false).acl.addAll(acl.entries(false));
        Path harmless = files.path("/harmless");
        files.add(harmless, false).acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                allow(OTHER, ServicePrincipalAcl.HARMLESS)));
        Path denied = files.path("/denied");
        files.add(denied, false).acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(OTHER)
                        .setPermissions(AclEntryPermission.READ_DATA).build()));
        Path open = files.path("/open");
        files.add(open, false).acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                allow(OTHER, EnumSet.of(AclEntryPermission.READ_DATA))));

        assertThat(acl.openExposure(empty)).containsInstanceOf(FileProtection.Exposure.EmptyAcl.class);
        assertThat(acl.openExposure(ownerOnly)).isEmpty();
        assertThat(acl.openExposure(harmless)).isEmpty();
        assertThat(acl.openExposure(denied)).isEmpty();
        assertThat(acl.openExposure(open)).contains(new FileProtection.Exposure.AclPrincipal("other"));
    }

    @Test
    @DisplayName("the ACL protection with a reader lets that account read, and nothing more")
    void aclWithAReader() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER, OTHER, false);
        Path folder = files.path("/folder");
        files.add(folder, true).acl.addAll(acl.entries(true));
        Path wider = files.path("/wider");
        files.add(wider, true).acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                allow(OTHER, EnumSet.of(AclEntryPermission.WRITE_DATA))));

        assertThat(acl.entries(true)).hasSize(2);
        assertThat(acl.directoryAttributes()[0].name()).isEqualTo("acl:acl");
        assertThat(acl.fileAttributes()[0].name()).isEqualTo("acl:acl");
        assertThat(acl.openExposure(folder)).isEmpty();
        assertThat(acl.openExposure(wider)).contains(new FileProtection.Exposure.AclPrincipal("other"));
    }

    @Test
    @DisplayName("the ACL protection lets the system and the administrators read when it is told to, and refuses another account")
    void aclAllowingAdministrativeReads() throws IOException {
        Assumptions.assumeTrue(FileKind.of(FileSystems.getDefault()) == FileKind.ACL,
                "the names of the system and the administrators are the host's (Windows)");
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        WellKnownAccounts host = WellKnownAccounts.host();
        Account system = new Account(host.nameOf(WellKnownAccount.SYSTEM));
        Path folder = files.path("/folder");
        files.add(folder, true).acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                allow(system, EnumSet.allOf(AclEntryPermission.class))));
        Path foreign = files.path("/foreign");
        files.add(foreign, true).acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                allow(OTHER, EnumSet.allOf(AclEntryPermission.class))));

        assertThat(new FileProtection.Acl(OWNER, null, true).openExposure(folder)).isEmpty();
        assertThat(new FileProtection.Acl(OWNER, null, false).openExposure(folder))
                .containsInstanceOf(FileProtection.Exposure.AclPrincipal.class);
        assertThat(new FileProtection.Acl(OWNER, null, true).openExposure(foreign))
                .contains(new FileProtection.Exposure.AclPrincipal("other"));
    }

    @Test
    @DisplayName("settle takes the ownership when asked and the owner is another, and replaces an exposed ACL with the policy ACL")
    void aclSettle() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER);
        Path folder = files.path("/folder");
        Node node = files.add(folder, true);
        node.owner = OTHER;
        node.acl.addAll(List.of(allow(OWNER, EnumSet.allOf(AclEntryPermission.class)),
                allow(OTHER, EnumSet.allOf(AclEntryPermission.class))));

        assertThat(acl.settle(folder, false)).as("another owner is left alone when not asked").isEmpty();
        assertThat(node.owner).isEqualTo(OTHER);
        assertThat(node.aclChanges).as("the ACL was replaced").isEqualTo(1);
        assertThat(node.acl).isEqualTo(acl.entries(true));

        Path file = files.path("/file");
        Node fileNode = files.add(file, false);
        fileNode.owner = OTHER;
        fileNode.acl.addAll(acl.entries(false));

        assertThat(acl.settle(file, true)).isEmpty();
        assertThat(fileNode.owner).isEqualTo(OWNER);
        assertThat(fileNode.ownerChanges).isEqualTo(1);
        assertThat(fileNode.aclChanges).as("an ACL that holds the policy is not set again").isZero();

        assertThat(acl.settle(file, true)).isEmpty();
        assertThat(fileNode.ownerChanges).as("an owner that is the account is not set again").isEqualTo(1);
    }

    // --- PrivateFolder ---

    @Test
    @DisplayName("a missing folder of a POSIX file system is made rwx------ and reported private; an existing one that group or other can reach is reported with its mode")
    void privateFolderOnPosix() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        AtomicInteger asked = new AtomicInteger();
        PrivateFolder.AclEntries acl = fileSystem -> {
            asked.incrementAndGet();
            return List.of();
        };
        Path made = files.path("/etc/veridger/update");
        Path open = files.path("/etc/veridger/open");
        files.add(open, true).permissions = PosixFilePermissions.fromString("rwxr-xr-x");

        assertThat(PrivateFolder.ensure(made, acl)).isEmpty();
        assertThat(PosixFilePermissions.toString(files.node(made).permissions)).isEqualTo("rwx------");
        assertThat(PrivateFolder.ensure(made, acl)).as("an existing private folder is used as it is").isEmpty();
        assertThat(PrivateFolder.ensure(open, acl)).contains(new FileProtection.Exposure.PosixMode("rwxr-xr-x"));
        assertThat(files.node(open).permissionChanges).as("an open folder is reported, not changed").isZero();
        assertThat(asked).as("no account is looked up for POSIX permissions").hasValue(0);
    }

    @Test
    @DisplayName("a folder of a file system with ACLs gets the ACL of the caller, made when missing, and nothing is reported")
    void privateFolderOnAcl() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        List<AclEntry> entries = new FileProtection.Acl(OWNER).entries(true);
        AtomicInteger asked = new AtomicInteger();
        PrivateFolder.AclEntries acl = fileSystem -> {
            asked.incrementAndGet();
            return entries;
        };
        Path made = files.path("C:/update");
        Path existing = files.path("C:/existing");
        Node node = files.add(existing, true);

        assertThat(PrivateFolder.ensure(made, acl)).isEmpty();
        assertThat(PrivateFolder.ensure(existing, acl)).isEmpty();

        assertThat(files.node(made).acl).isEqualTo(entries);
        assertThat(node.acl).isEqualTo(entries);
        assertThat(asked).hasValue(2);
    }

    // --- AclAccess ---

    @Test
    @DisplayName("the ACL of a path is read and put back only when it changed, and a file system without ACLs is refused")
    void aclAccess() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        Path folder = files.path("C:/folder");
        Node node = files.add(folder, true);
        List<AclEntry> original = new FileProtection.Acl(OWNER).entries(true);
        AclAccess.set(folder, original);

        List<AclEntry> saved = AclAccess.read(folder);
        assertThat(saved).isEqualTo(original);

        AclAccess.set(folder, new FileProtection.Acl(OTHER).entries(true));
        AclAccess.restore(folder, saved);
        assertThat(node.acl).isEqualTo(original);
        int changes = node.aclChanges;
        AclAccess.restore(folder, saved);
        assertThat(node.aclChanges).as("an ACL that is as it was is not set again").isEqualTo(changes);

        InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path plain = posix.path("/plain");
        posix.add(plain, false);
        assertThatThrownBy(() -> AclAccess.read(plain)).isInstanceOf(IOException.class).hasMessageContaining("no ACLs");
    }

    @Test
    @DisplayName("select of a file system chooses the protection of its kind")
    void selectOfAnInMemoryFileSystem() throws IOException {
        Optional<FileProtection> posix = FileProtection.select(new InMemoryFileSystem(InMemoryFileSystem.POSIX),
                fileSystem -> new FileProtection.Acl(OWNER));
        assertThat(posix).containsInstanceOf(FileProtection.Posix.class);
        Optional<FileProtection> acl = FileProtection.select(new InMemoryFileSystem(InMemoryFileSystem.ACL),
                fileSystem -> new FileProtection.Acl(OWNER));
        assertThat(acl).containsInstanceOf(FileProtection.Acl.class);
    }

    @Test
    @DisplayName("ACL, DOS, POSIX, and PrivateFolder operations refuse links, reparse points, non-directories, and missing views")
    void linkReparseNonDirectoryAndMissingViewGuards() throws IOException {
        InMemoryFileSystem aclFs = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        List<AclEntry> ownerEntries = new FileProtection.Acl(OWNER).entries(true);
        FileProtection.Acl protection = new FileProtection.Acl(OWNER);

        Path reparseDir = aclFs.path("C:/junction");
        Node reparseNode = aclFs.add(reparseDir, true);
        reparseNode.other = true;
        assertThatThrownBy(() -> AclAccess.read(reparseDir)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> AclAccess.set(reparseDir, ownerEntries)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> AclAccess.restore(reparseDir, ownerEntries)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> protection.openExposure(reparseDir)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> protection.settle(reparseDir, true)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PrivateFolder.ensure(reparseDir, fs -> ownerEntries))
                .isInstanceOf(FileSystemException.class);

        Path regularFile = aclFs.path("C:/regular");
        aclFs.add(regularFile, false);
        assertThatThrownBy(() -> PrivateFolder.ensure(regularFile, fs -> ownerEntries))
                .isInstanceOf(FileSystemException.class);

        Path emptyDesired = aclFs.path("C:/empty-acl");
        assertThat(PrivateFolder.ensure(emptyDesired, fs -> List.of()))
                .containsInstanceOf(FileProtection.Exposure.EmptyAcl.class);

        InMemoryFileSystem noAclView = new InMemoryFileSystem(InMemoryFileSystem.ACL).withoutView("acl");
        Path plainNoAcl = noAclView.path("C:/plain");
        noAclView.add(plainNoAcl, true);
        assertThatThrownBy(() -> AclAccess.set(plainNoAcl, ownerEntries)).isInstanceOf(IOException.class)
                .hasMessageContaining("no ACLs");
        assertThatThrownBy(() -> AclAccess.restore(plainNoAcl, ownerEntries)).isInstanceOf(IOException.class)
                .hasMessageContaining("no ACLs");
        assertThatThrownBy(() -> protection.openExposure(plainNoAcl)).isInstanceOf(IOException.class)
                .hasMessageContaining("no ACLs");

        InMemoryFileSystem dosFs = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY);
        Path dosJunction = dosFs.path("C:/dos-junction");
        Node dosJunctionNode = dosFs.add(dosJunction, true);
        dosJunctionNode.other = true;
        assertThatThrownBy(() -> FileModes.makeReadOnly(dosJunction)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> FileModes.makeWritable(dosJunction)).isInstanceOf(FileSystemException.class);
        assertThat(dosJunctionNode.readOnly).isFalse();

        InMemoryFileSystem posixFs = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path posixOther = posixFs.path("/other");
        Node posixOtherNode = posixFs.add(posixOther, true);
        posixOtherNode.other = true;
        assertThatThrownBy(() -> FileModes.apply(posixOther, FileModes.PRIVATE)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PosixAccess.give(posixOther, FileModes.PRIVATE_DIRECTORY, null, null))
                .isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> new FileProtection.Posix().openExposure(posixOther))
                .isInstanceOf(FileSystemException.class);
    }
}
