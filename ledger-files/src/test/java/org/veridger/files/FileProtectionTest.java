// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.files.FilesFixtures.OTHER;
import static org.veridger.files.FilesFixtures.OWNER;
import static org.veridger.files.FilesFixtures.allow;
import static org.veridger.files.FilesFixtures.deny;
import static org.veridger.files.FilesFixtures.fullControl;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.files.FileProtection.Exposure;
import org.veridger.testing.files.InMemoryFileSystem.Account;
import org.veridger.testing.files.InMemoryFileSystem.Node;
import org.veridger.testing.files.InMemoryFileSystem;

/** The protection of a new private path, chosen by the kind of the file system: POSIX modes, an owner-only ACL, or none. */
class FileProtectionTest {

    private static final String REF = "org.veridger.files.InMemoryViewsTest.";

    @Test
    @VeridgerCase(testRef = REF + "selectOfAnInMemoryFileSystem()")
    @DisplayName("select chooses POSIX, the ACL of the caller (asked only on an ACL volume) or nothing, by the volume of the path")
    void selectChoosesByTheKind() throws IOException {
        AtomicInteger asked = new AtomicInteger();
        FileProtection.AclChoice choice = _ -> {
            asked.incrementAndGet();
            return new FileProtection.Acl(OWNER);
        };
        try (InMemoryFileSystem acl = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withStoreViews(InMemoryFileSystem.ACL);
                InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(InMemoryFileSystem.POSIX);
                InMemoryFileSystem neither = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(FileSystemWithViews.NEITHER)) {
            Path aclFolder = acl.path("/acl");
            acl.add(aclFolder, true);

            assertThat(FileProtection.select(folderIn(posix), choice)).containsInstanceOf(FileProtection.Posix.class);
            assertThat(asked).hasValue(0);
            assertThat(FileProtection.select(aclFolder, choice)).contains(new FileProtection.Acl(OWNER));
            assertThat(FileProtection.select(aclFolder.resolve("not-yet"), choice)).contains(new FileProtection.Acl(OWNER));
            assertThat(asked).hasValue(2);
            assertThat(FileProtection.select(folderIn(neither), choice)).isEmpty();
            assertThat(asked).hasValue(2);
        }
    }

    private static Path folderIn(InMemoryFileSystem files) {
        Path folder = files.path("/folder");
        files.add(folder, true);
        return folder;
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileProtectionTest.unprotectedLeavesDefaults(Path)")
    @DisplayName("Unprotected gives no creation attribute and finds no exposure, whatever the file")
    void unprotectedLeavesDefaults(@TempDir Path temp) throws IOException {
        FileProtection protection = new FileProtection.Unprotected();
        Path file = Files.createFile(temp.resolve("plain.txt"));

        assertThat(protection.directoryAttributes()).isEmpty();
        assertThat(protection.fileAttributes()).isEmpty();
        assertThat(protection.openExposure(file)).isEmpty();
        assertThat(protection.settle(file, true)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = REF + "posixCreationAttributes()")
    @DisplayName("the POSIX protection creates folders rwx------ and files rw-------")
    void posixCreationAttributes() {
        FileProtection posix = new FileProtection.Posix();

        assertThat(posix.directoryAttributes()).singleElement().satisfies(attribute -> {
            assertThat(attribute.name()).isEqualTo("posix:permissions");
            assertThat(attribute.value()).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        });
        assertThat(posix.fileAttributes()).singleElement().extracting(FileAttribute::value)
                .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    }

    @Test
    @VeridgerCase(testRef = REF + "posixExposure()")
    @DisplayName("the POSIX protection reports the mode when any group or other bit is set, and nothing when only the owner has bits; "
            + "settling a POSIX path is inspecting it")
    void posixExposure() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            FileProtection posix = new FileProtection.Posix();
            Path closed = files.path("/closed");
            files.add(closed, false).permissions = PosixFilePermissions.fromString("rwx------");

            assertThat(posix.openExposure(closed)).isEmpty();
            for (String mode : new String[] {"rw-r-----", "rw--w----", "rw---x---", "rw----r--", "rw-----w-", "rwx-----x"}) {
                Path open = files.path("/" + mode);
                files.add(open, false).permissions = PosixFilePermissions.fromString(mode);
                assertThat(posix.openExposure(open)).as(mode).contains(new Exposure.PosixMode(mode));
                assertThat(posix.settle(open, true)).contains(new Exposure.PosixMode(mode));
                assertThat(Objects.requireNonNull(files.node(open)).permissionChanges).isZero();
            }
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileProtectionTest.posixChecksModes(Path)")
    @DisplayName("on a POSIX host a file made with the POSIX protection is private, and is reported once the group may read it")
    void posixOnTheHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.POSIX, "modes exist on a POSIX file system only");
        FileProtection.Posix posix = new FileProtection.Posix();
        Path file = Files.createFile(temp.resolve("secret.txt"), posix.fileAttributes());

        assertThat(posix.openExposure(file)).isEmpty();
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertThat(posix.openExposure(file)).contains(new Exposure.PosixMode("rw-r-----"));
    }

    @Test
    @VeridgerCase(testRef = REF + "aclExposure()")
    @DisplayName("the ACL protection reports an empty ACL and an ALLOW entry of another account that grants more than metadata, and "
            + "nothing for the owner, a harmless entry or a DENY entry")
    void aclExposure() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER);

        assertThat(acl.openExposure(path(files, "/empty"))).contains(new Exposure.EmptyAcl());
        assertThat(acl.openExposure(path(files, "/owner-only", acl.entries(false).toArray(AclEntry[]::new)))).isEmpty();
        assertThat(acl.openExposure(path(files, "/harmless", fullControl(OWNER), allow(OTHER, ServicePrincipalAcl.HARMLESS))))
                .isEmpty();
        assertThat(acl.openExposure(path(files, "/denied", fullControl(OWNER), deny(OTHER, AclEntryPermission.READ_DATA)))).isEmpty();
        assertThat(acl.openExposure(path(files, "/open", fullControl(OWNER), allow(OTHER, EnumSet.of(AclEntryPermission.READ_DATA)))))
                .contains(new Exposure.AclPrincipal("other"));
        assertThat(acl.openExposure(path(files, "/metadata-and-more", fullControl(OWNER),
                allow(OTHER, EnumSet.of(AclEntryPermission.READ_ATTRIBUTES, AclEntryPermission.WRITE_ATTRIBUTES)))))
                .contains(new Exposure.AclPrincipal("other"));
    }

    @Test
    @VeridgerCase(testRef = REF + "aclWithAReader()")
    @DisplayName("the ACL protection with a reader lets that account read a folder, and reports it when it may write")
    void aclWithAReader() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER, OTHER, false);

        assertThat(acl.entries(true)).hasSize(2);
        assertThat(acl.entries(false)).hasSize(2);
        assertThat(acl.directoryAttributes()).singleElement().satisfies(attribute -> {
            assertThat(attribute.name()).isEqualTo("acl:acl");
            assertThat(attribute.value()).isEqualTo(acl.entries(true));
        });
        assertThat(acl.fileAttributes()).singleElement().extracting(FileAttribute::value).isEqualTo(acl.entries(false));
        assertThat(acl.openExposure(folder(files, "/folder", acl.entries(true).toArray(AclEntry[]::new)))).isEmpty();
        assertThat(acl.openExposure(path(files, "/wider", fullControl(OWNER), allow(OTHER, EnumSet.of(AclEntryPermission.WRITE_DATA)))))
                .contains(new Exposure.AclPrincipal("other"));
        assertThat(new FileProtection.Acl(OWNER).openExposure(folder(files, "/read", acl.entries(true).toArray(AclEntry[]::new))))
                .as("without the reader its entry is an exposure").contains(new Exposure.AclPrincipal("other"));
    }

    @Test
    @DisplayName("the reader of a file may read it as the ACL of a file grants it, and no more: the right to run it, which the read "
            + "of a folder holds, is an exposure on a file")
    void theReaderOfAFileHasTheReadOfAFile() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER, OTHER, false);

        assertThat(acl.openExposure(path(files, "/file", acl.entries(false).toArray(AclEntry[]::new)))).isEmpty();
        assertThat(acl.openExposure(path(files, "/runnable", fullControl(OWNER), allow(OTHER, ServicePrincipalAcl.READ_FOLDER))))
                .contains(new Exposure.AclPrincipal("other"));
        assertThat(acl.openExposure(folder(files, "/listed", fullControl(OWNER), allow(OTHER, ServicePrincipalAcl.READ_FOLDER))))
                .as("on a folder the same entry is the read the reader is given").isEmpty();
        Path inherited = path(files, "/inherited", acl.entries(true).toArray(AclEntry[]::new));
        assertThat(acl.settle(inherited, false)).as("settling a file puts the read of a file in its place").isEmpty();
        assertThat(Objects.requireNonNull(files.node(inherited)).acl).isEqualTo(acl.entries(false));
    }

    @Test
    @VeridgerCase(testRef = REF + "aclAllowingAdministrativeReads()")
    @DisplayName("the ACL protection lets the system and the administrators in when it is told to, and still refuses another account")
    void aclAllowingAdministrativeReads() throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.ACL, "the names of the system and the administrators are the host's");
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        Account system = new Account(WellKnownAccounts.host().nameOf(WellKnownAccount.SYSTEM));
        Path folder = path(files, "/folder", fullControl(OWNER), fullControl(system));
        Path foreign = path(files, "/foreign", fullControl(OWNER), fullControl(OTHER));

        assertThat(new FileProtection.Acl(OWNER, null, true).openExposure(folder)).isEmpty();
        assertThat(new FileProtection.Acl(OWNER, null, false).openExposure(folder)).contains(new Exposure.AclPrincipal(system.name()));
        assertThat(new FileProtection.Acl(OWNER, null, true).openExposure(foreign)).contains(new Exposure.AclPrincipal("other"));
    }

    @Test
    @VeridgerCase(testRef = REF + "aclSettle()")
    @DisplayName("settle takes the ownership only when asked and the owner is another, and replaces an exposed ACL with the policy ACL "
            + "of a folder or of a file; an owner and an ACL that are right are not set again")
    void aclSettle() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        FileProtection.Acl acl = new FileProtection.Acl(OWNER);
        Path folder = path(files, "/folder", fullControl(OWNER), fullControl(OTHER));
        Node folderNode = Objects.requireNonNull(files.node(folder));
        folderNode.directory = true;
        folderNode.owner = OTHER;
        Path file = path(files, "/file", acl.entries(false).toArray(AclEntry[]::new));
        Node fileNode = Objects.requireNonNull(files.node(file));
        fileNode.owner = OTHER;
        Path exposedFile = path(files, "/exposed", fullControl(OTHER));

        assertThat(acl.settle(folder, false)).isEmpty();
        assertThat(folderNode.owner).isEqualTo(OTHER);
        assertThat(folderNode.aclChanges).isEqualTo(1);
        assertThat(folderNode.acl).isEqualTo(acl.entries(true));
        assertThat(acl.settle(file, true)).isEmpty();
        assertThat(fileNode.owner).isEqualTo(OWNER);
        assertThat(fileNode.ownerChanges).isEqualTo(1);
        assertThat(fileNode.aclChanges).isZero();
        assertThat(acl.settle(file, true)).isEmpty();
        assertThat(fileNode.ownerChanges).isEqualTo(1);
        assertThat(acl.settle(exposedFile, true)).isEmpty();
        assertThat(Objects.requireNonNull(files.node(exposedFile)).acl).isEqualTo(acl.entries(false));
        try (InMemoryFileSystem leaky = new InMemoryFileSystem(InMemoryFileSystem.ACL).withPersistentExposure("stranger")) {
            assertThat(acl.settle(path(leaky, "/x", fullControl(OWNER)), true))
                    .as("what stays exposed after the settlement is reported").contains(new Exposure.AclPrincipal("stranger"));
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileProtectionTest.aclSettlesOpenEntries(Path)")
    @DisplayName("on an ACL host a file made with the owner-only ACL and opened to Everyone is reported, and settled to private")
    void aclOnTheHost(@TempDir Path temp) throws IOException {
        FileSystem fs = temp.getFileSystem();
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.ACL, "ACLs exist on a file system with ACLs only");
        UserPrincipal owner = ProcessAccount.principal(fs);
        FileProtection.Acl ownerOnly = new FileProtection.Acl(owner);
        Path dir = Files.createDirectory(temp.resolve("private"), ownerOnly.directoryAttributes());
        Path file = Files.createFile(dir.resolve("secret.txt"), ownerOnly.fileAttributes());
        UserPrincipal everyone = ServicePrincipalAcl.principal(fs, WellKnownAccount.EVERYONE, WellKnownAccounts.host());
        AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
        List<AclEntry> widened = new ArrayList<>(view.getAcl());
        widened.add(allow(everyone, EnumSet.of(AclEntryPermission.READ_DATA)));
        view.setAcl(widened);

        assertThat(ownerOnly.openExposure(file)).contains(new Exposure.AclPrincipal(everyone.getName()));
        assertThat(ownerOnly.settle(file, true)).isEmpty();
        assertThat(ownerOnly.openExposure(file)).isEmpty();
        assertThat(new FileProtection.Acl(owner, ServicePrincipalAcl.principal(fs), false).entries(false)).hasSize(2);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileKindVolumeTest.volumeAwareFileKindAndCallers()")
    @DisplayName("on the host the protection chosen for a path that does not exist yet is the one of its volume, and the private temporary "
            + "paths made there can be made read-only and writable again")
    void theCallersOnTheHost(@TempDir Path temp) throws IOException {
        Path nested = temp.resolve("a").resolve("b").resolve("leaf.txt");
        FileKind kind = FileKind.of(Files.getFileStore(temp));

        Optional<FileProtection> selected = FileProtection.select(nested, fs -> new FileProtection.Acl(ProcessAccount.principal(fs)));
        Path file = PrivateTemp.file(temp, "vol-", ".tmp");
        FileModes.makeReadOnly(file);
        FileModes.makeWritable(file);

        assertThat(selected.isPresent()).isEqualTo(kind != FileKind.OTHER);
        assertThat(FileModes.creation(nested, FileModes.PRIVATE)).hasSize(kind == FileKind.POSIX ? 1 : 0);
        assertThat(file).isRegularFile();
        assertThat(selected.orElseThrow().openExposure(file)).isEmpty();
        assertThat(PrivateTemp.directory(temp, "voldir-")).isDirectory();
    }

    @Test
    @DisplayName("an exposure says in one set of words what is open, for every user of the module: the empty ACL, the mode, the account")
    void anExposureDescribesWhatIsOpen() {
        assertThat(new Exposure.EmptyAcl().describe()).isEqualTo("an ACL without an entry");
        assertThat(new Exposure.PosixMode("rw-r-----").describe()).isEqualTo("rw-r-----");
        assertThat(new Exposure.AclPrincipal("other").describe()).isEqualTo("an ACL that allows other");
    }

    private static Path path(InMemoryFileSystem files, String name, AclEntry... acl) {
        Path path = files.path(name);
        files.add(path, false).acl.addAll(List.of(acl));
        return path;
    }

    private static Path folder(InMemoryFileSystem files, String name, AclEntry... acl) {
        Path path = files.path(name);
        files.add(path, true).acl.addAll(List.of(acl));
        return path;
    }
}
