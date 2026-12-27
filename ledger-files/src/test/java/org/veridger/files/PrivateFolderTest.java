// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.files.FilesFixtures.OWNER;
import static org.veridger.files.FilesFixtures.allow;
import static org.veridger.files.FilesFixtures.deny;
import static org.veridger.files.FilesFixtures.fullControl;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.PosixFilePermissions;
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
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection.Exposure;
import org.veridger.testing.files.InMemoryFileSystem.Account;
import org.veridger.testing.files.InMemoryFileSystem.Node;
import org.veridger.testing.files.InMemoryFileSystem;

/**
 * The private folder of a program of the host: rwx------ and a report of a folder that group or other reach where there are POSIX
 * permissions, the ACL that the caller names where there are ACLs (the accounts are looked up there only), a refusal where there is
 * neither.
 */
@VeridgerKind("UNIT")
class PrivateFolderTest {

    /** The account of the process of these tests on a file system in memory: the one a new node belongs to. */
    private static final Account ACCOUNT = new Account("user");
    private static final Account ADMINISTRATORS = new Account("HOST\\Administrators");
    private static final Account SYSTEM = new Account("HOST\\System");
    private static final WellKnownAccounts WELL_KNOWN = account -> switch (account) {
        case SYSTEM -> SYSTEM.name();
        case ADMINISTRATORS -> ADMINISTRATORS.name();
        default -> throw new IllegalArgumentException("not asked for: " + account);
    };

    private static Optional<Exposure> ensure(Path directory, PrivateFolder.AclEntries acl) throws IOException {
        return PrivateFolder.ensure(directory, FileKind.of(directory), acl, ACCOUNT.name(), WELL_KNOWN);
    }

    /** The ACL of the folder is its owner alone (the owner of {@code near} on the host); counts how often it is asked for. */
    private static PrivateFolder.AclEntries ownerOnly(Path near, AtomicInteger asked) {
        return _ -> {
            asked.incrementAndGet();
            return ServicePrincipalAcl.ownerOnly(Files.getOwner(near), true);
        };
    }

    private static PrivateFolder.AclEntries counted(List<AclEntry> entries, AtomicInteger asked) {
        return _ -> {
            asked.incrementAndGet();
            return entries;
        };
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2291")
    @DisplayName("POSIX: a missing folder is made rwx------ and is private, an existing private one is used as it is, an open one is "
            + "reported with its mode and not changed; no account is looked up")
    void onPosix() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            AtomicInteger asked = new AtomicInteger();
            PrivateFolder.AclEntries acl = counted(List.of(), asked);
            Path made = files.path("/etc/veridger/update");
            Path open = files.path("/etc/veridger/open");
            files.add(open, true).permissions = PosixFilePermissions.fromString("rwxr-xr-x");

            assertThat(ensure(made, acl)).isEmpty();
            assertThat(PosixFilePermissions.toString(Objects.requireNonNull(files.node(made)).permissions)).isEqualTo("rwx------");
            assertThat(ensure(made, acl)).isEmpty();
            assertThat(ensure(open, acl)).contains(new Exposure.PosixMode("rwxr-xr-x"));
            assertThat(Objects.requireNonNull(files.node(open)).permissionChanges).isZero();
            assertThat(asked).hasValue(0);
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2297")
    @DisplayName("ACL: a missing folder is made with the ACL of the caller and an existing one gets it, and nothing is reported")
    void onAcl() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            List<AclEntry> entries = new FileProtection.Acl(OWNER).entries(true);
            AtomicInteger asked = new AtomicInteger();
            Path made = files.path("C:/update");
            Path existing = files.path("C:/existing");
            Node node = files.add(existing, true);
            node.acl.add(fullControl(FilesFixtures.OTHER));

            assertThat(ensure(made, counted(entries, asked))).isEmpty();
            assertThat(ensure(existing, counted(entries, asked))).isEmpty();
            assertThat(Objects.requireNonNull(files.node(made)).acl).isEqualTo(entries);
            assertThat(Objects.requireNonNull(files.node(made)).directory).isTrue();
            assertThat(node.acl).isEqualTo(entries);
            assertThat(asked).hasValue(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8076")
    @Test
    @DisplayName("an existing folder of another account is refused and nothing of it is changed, however closed it is and whatever it "
            + "allows this account; no ACL is asked for")
    void aFolderOfAnotherAccountIsRefused() {
        try (InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
                InMemoryFileSystem acl = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            AtomicInteger asked = new AtomicInteger();
            Path closed = posix.path("/closed");
            Node closedNode = posix.add(closed, true);
            closedNode.owner = FilesFixtures.OTHER;
            closedNode.permissions = PosixFilePermissions.fromString(FileModes.PRIVATE_DIRECTORY);
            Path granted = acl.path("C:/granted");
            Node grantedNode = acl.add(granted, true);
            grantedNode.owner = FilesFixtures.OTHER;
            grantedNode.acl.add(fullControl(ACCOUNT));

            for (Path foreign : new Path[] {closed, granted}) {
                assertThatThrownBy(() -> ensure(foreign, counted(List.of(fullControl(ACCOUNT)), asked)))
                        .isInstanceOf(FileSystemException.class).hasMessageContaining("does not belong to the account");
            }

            assertThat(closedNode.permissionChanges + closedNode.ownerChanges).isZero();
            assertThat(grantedNode.aclChanges + grantedNode.ownerChanges).isZero();
            assertThat(asked).hasValue(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8077")
    @Test
    @DisplayName("ACL: an existing folder of the system or of the administrators gets the ACL of the caller, as one of the account does")
    void aFolderOfAnAdministrativeAccountIsUsed() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            List<AclEntry> entries = List.of(fullControl(ACCOUNT));
            for (Account owner : new Account[] {SYSTEM, ADMINISTRATORS}) {
                Path folder = files.path("C:/" + owner.name().substring("HOST\\".length()));
                Node node = files.add(folder, true);
                node.owner = owner;

                assertThat(ensure(folder, counted(entries, new AtomicInteger()))).isEmpty();
                assertThat(node.acl).isEqualTo(entries);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5927")
    @Test
    @DisplayName("ACL: what the folder still grants beyond the entries the caller named is reported: another account, more than its "
            + "entry allows, or an account that the caller only denied; an empty ACL is reported as such")
    void anAclThatGrantsMoreIsReported() throws IOException {
        Account stranger = new Account("stranger");
        try (InMemoryFileSystem leaky = new InMemoryFileSystem(InMemoryFileSystem.ACL).withPersistentExposure("stranger");
                InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            AtomicInteger asked = new AtomicInteger();

            assertThat(PrivateFolder.ensure(leaky.path("/a"), counted(List.of(fullControl(OWNER)), asked)))
                    .contains(new Exposure.AclPrincipal("stranger"));
            assertThat(PrivateFolder.ensure(leaky.path("/b"), counted(List.of(fullControl(OWNER), deny(stranger,
                    AclEntryPermission.READ_DATA)), asked))).contains(new Exposure.AclPrincipal("stranger"));
            assertThat(PrivateFolder.ensure(leaky.path("/c"), counted(List.of(fullControl(OWNER), allow(stranger,
                    EnumSet.of(AclEntryPermission.READ_ATTRIBUTES))), asked))).contains(new Exposure.AclPrincipal("stranger"));
            assertThat(PrivateFolder.ensure(leaky.path("/d"), counted(List.of(fullControl(OWNER), allow(stranger,
                    EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA))), asked))).isEmpty();
            assertThat(PrivateFolder.ensure(files.path("/e"), counted(List.of(fullControl(OWNER), allow(FilesFixtures.OTHER,
                    ServicePrincipalAcl.HARMLESS), deny(FilesFixtures.OTHER, AclEntryPermission.WRITE_DATA)), asked))).isEmpty();
            assertThat(PrivateFolder.ensure(files.path("/empty"), counted(List.of(), asked))).contains(new Exposure.EmptyAcl());
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2276")
    @DisplayName("a file system with neither POSIX permissions nor ACLs is refused before anything is made or looked up")
    void aFileSystemWithNeitherIsRefused(@TempDir Path temp) {
        Path folder = temp.resolve("schema-update");
        AtomicInteger asked = new AtomicInteger();
        try (InMemoryFileSystem neither = new InMemoryFileSystem(FileSystemWithViews.NEITHER)) {
            assertThatThrownBy(() -> PrivateFolder.ensure(folder, FileKind.OTHER, ownerOnly(temp, asked), ACCOUNT.name(), WELL_KNOWN))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("neither POSIX permissions nor ACLs");
            assertThatThrownBy(() -> PrivateFolder.ensure(neither.path("/f"), ownerOnly(temp, asked))).isInstanceOf(IOException.class)
                    .hasMessageContaining("neither POSIX permissions nor ACLs");
            assertThat(folder).doesNotExist();
            assertThat(neither.nodePaths()).isEmpty();
            assertThat(asked).hasValue(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5928")
    @Test
    @DisplayName("a reparse point and a regular file are refused on either kind, before the ACL is looked up or anything changes")
    void aReparsePointOrAFileIsRefused() {
        AtomicInteger asked = new AtomicInteger();
        try (InMemoryFileSystem aclFs = new InMemoryFileSystem(InMemoryFileSystem.ACL);
                InMemoryFileSystem posixFs = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            for (InMemoryFileSystem files : new InMemoryFileSystem[] {aclFs, posixFs}) {
                Path junction = files.path("/junction");
                Node junctionNode = files.add(junction, true);
                junctionNode.other = true;
                Path file = files.path("/regular");
                files.add(file, false);

                assertThatThrownBy(() -> PrivateFolder.ensure(junction, counted(List.of(), asked))).isInstanceOf(FileSystemException.class);
                assertThatThrownBy(() -> PrivateFolder.ensure(file, counted(List.of(), asked))).isInstanceOf(FileSystemException.class)
                        .hasMessageContaining("not a directory");
                assertThat(junctionNode.aclChanges + junctionNode.permissionChanges).isZero();
            }
        }
        assertThat(asked).hasValue(0);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2280")
    @DisplayName("on the host a missing folder is made private: rwx------ without a lookup where there are modes, the named ACL where "
            + "there are ACLs")
    void aMissingFolderOfTheHost(@TempDir Path temp) throws IOException {
        Path folder = temp.resolve("schema-update");
        AtomicInteger asked = new AtomicInteger();

        assertThat(PrivateFolder.ensure(folder, ownerOnly(temp, asked))).isEmpty();

        assertThat(folder).isDirectory();
        if (FilesFixtures.hostKind() == FileKind.POSIX) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder))).isEqualTo(FileModes.PRIVATE_DIRECTORY);
            assertThat(asked).hasValue(0);
        } else {
            assertThat(asked).hasValue(1);
            assertThat(new FileProtection.Acl(Files.getOwner(temp)).openExposure(folder)).isEmpty();
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2279")
    @DisplayName("on an ACL host an existing folder gets the named ACL in place of what it had and is private afterwards")
    void anExistingFolderOfAnAclHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.ACL, "ACLs are replaced on a file system with ACLs only");
        Path folder = Files.createDirectory(temp.resolve("schema-update"));
        AtomicInteger asked = new AtomicInteger();

        assertThat(PrivateFolder.ensure(folder, ownerOnly(temp, asked))).isEmpty();
        assertThat(asked).hasValue(1);
        assertThat(new FileProtection.Acl(Files.getOwner(temp)).openExposure(folder)).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2278")
    @DisplayName("on a POSIX host an existing folder that group or other can reach is reported with its mode and not changed; a "
            + "private one passes")
    void anExistingOpenFolderOfAPosixHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path open = Files.createDirectory(temp.resolve("open"));
        Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path closed = Files.createDirectory(temp.resolve("closed"));
        Files.setPosixFilePermissions(closed, PosixFilePermissions.fromString(FileModes.PRIVATE_DIRECTORY));

        assertThat(PrivateFolder.ensure(open, ownerOnly(temp, new AtomicInteger()))).contains(new Exposure.PosixMode("rwxr-xr-x"));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(open))).isEqualTo("rwxr-xr-x");
        assertThat(PrivateFolder.ensure(closed, ownerOnly(temp, new AtomicInteger()))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7956")
    @Test
    @DisplayName("a folder that this call made and that another account can still reach is reported and gone again; one that was there is "
            + "reported and stays")
    void aNewFolderThatStaysOpenIsGoneAgain() throws IOException {
        try (InMemoryFileSystem leaky = new InMemoryFileSystem(InMemoryFileSystem.ACL).withPersistentExposure("stranger")) {
            PrivateFolder.AclEntries owner = _ -> List.of(fullControl(OWNER));
            Path existing = leaky.path("/existing");
            leaky.add(existing, true);

            assertThat(ensure(leaky.path("/new"), owner)).contains(new Exposure.AclPrincipal("stranger"));
            assertThat(ensure(existing, owner)).contains(new Exposure.AclPrincipal("stranger"));

            assertThat(leaky.nodePaths()).containsExactly("/existing");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8078")
    @Test
    @DisplayName("a folder that stays open is not deleted through a link that has taken the place of the folder above it")
    void aNewFolderIsNotDeletedThroughALink() {
        try (InMemoryFileSystem leaky = new InMemoryFileSystem(InMemoryFileSystem.ACL).withPersistentExposure("stranger")) {
            Node above = leaky.add(leaky.path("/above"), true);
            PrivateFolder.AclEntries whileTheFolderIsSwapped = _ -> {
                above.link = true;
                return List.of(fullControl(ACCOUNT));
            };

            assertThatThrownBy(() -> ensure(leaky.path("/above/new"), whileTheFolderIsSwapped))
                    .isInstanceOf(PathGuards.LinkException.class);

            assertThat(leaky.nodePaths()).containsExactlyInAnyOrder("/above", "/above/new");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8140")
    @Test
    @DisplayName("no folder is made, and none that is there is changed, below a link")
    void nothingIsMadeOrChangedBelowALink() {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            files.add(files.path("/above"), true).link = true;
            files.add(files.path("/above/existing"), true);
            AtomicInteger asked = new AtomicInteger();

            for (String name : List.of("new", "existing")) {
                assertThatThrownBy(() -> ensure(files.path("/above/" + name), counted(List.of(fullControl(ACCOUNT)), asked)))
                        .isInstanceOf(PathGuards.LinkException.class);
            }

            assertThat(files.nodePaths()).containsExactlyInAnyOrder("/above", "/above/existing");
            assertThat(asked).as("no ACL is made").hasValue(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7957")
    @Test
    @DisplayName("a folder that this call made is gone again when its ACL cannot be set; one that was there stays")
    void aNewFolderWhoseAclCannotBeSetIsGoneAgain() {
        try (InMemoryFileSystem closed = new InMemoryFileSystem(InMemoryFileSystem.ACL).withoutView("acl")) {
            PrivateFolder.AclEntries owner = _ -> List.of(fullControl(OWNER));
            Path existing = closed.path("/existing");
            closed.add(existing, true);

            assertThatThrownBy(() -> ensure(closed.path("/new"), owner)).isInstanceOf(IOException.class)
                    .hasMessageContaining("has no ACLs");
            assertThatThrownBy(() -> ensure(existing, owner)).isInstanceOf(IOException.class);

            assertThat(closed.nodePaths()).containsExactly("/existing");
        }
    }
}
