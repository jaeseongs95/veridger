// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.files.FilesFixtures.OTHER;
import static org.veridger.files.FilesFixtures.OWNER;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.InMemoryFileSystem.Node;
import org.veridger.testing.files.InMemoryFileSystem;

/** The ACL of a folder of a host: set, read first and put back when a run fails; the owner is never changed. */
@VeridgerKind("UNIT")
class AclAccessTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2299")
    @DisplayName("the ACL is set, read back, and put back only when it changed; the owner stays; a file system without ACLs is refused")
    void setReadRestore() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL);
                InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            Path folder = files.path("C:/folder");
            Node node = files.add(folder, true);
            List<AclEntry> original = new FileProtection.Acl(OWNER).entries(true);
            Path plain = posix.path("/plain");
            posix.add(plain, false);

            AclAccess.set(folder, original);
            List<AclEntry> saved = AclAccess.read(folder);
            AclAccess.set(folder, new FileProtection.Acl(OTHER).entries(true));
            AclAccess.restore(folder, saved);
            int changes = node.aclChanges;
            AclAccess.restore(folder, saved);

            assertThat(saved).isEqualTo(original);
            assertThat(node.acl).isEqualTo(original);
            assertThat(changes).isEqualTo(3);
            assertThat(node.aclChanges).as("an ACL that is as it was is not set again").isEqualTo(changes);
            assertThat(node.ownerChanges).isZero();
            assertThatThrownBy(() -> AclAccess.read(plain)).isInstanceOf(IOException.class).hasMessageContaining("no ACLs");
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2349")
    @DisplayName("on an ACL host set gives the folder the owner-only ACL, read finds it, restore puts the first ACL back, twice over")
    void onAnAclHost(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.ACL, "ACLs exist on a file system with ACLs only");
        Path folder = Files.createDirectory(temp.resolve("folder"));
        List<AclEntry> before = AclAccess.read(folder);
        UserPrincipal owner = Files.getOwner(folder);

        AclAccess.set(folder, ServicePrincipalAcl.ownerOnly(owner, true));
        assertThat(new FileProtection.Acl(owner).openExposure(folder)).isEmpty();
        assertThat(AclAccess.read(folder)).isNotEmpty().allSatisfy(entry -> assertThat(entry.principal()).isEqualTo(owner));
        AclAccess.restore(folder, before);
        assertThat(AclAccess.read(folder)).isEqualTo(before);
        AclAccess.restore(folder, before);
        assertThat(AclAccess.read(folder)).isEqualTo(before);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8864")
    @DisplayName("keeping out what the folders above give works on an ACL host and does nothing elsewhere, where asking the ACL access for it is an IOException")
    void inheritanceOnAnyHost(@TempDir Path temp) throws IOException {
        Path folder = Files.createDirectory(temp.resolve("folder"));

        PinnedDirectory.keepOutInherited(folder);

        if (FilesFixtures.hostKind() == FileKind.ACL) {
            assertThat(AclAccess.keepsOutInherited(folder)).isTrue();
        } else {
            assertThat(PinnedDirectory.keepsOutInherited(folder)).isFalse();
            assertThatThrownBy(() -> AclAccess.keepsOutInherited(folder)).isInstanceOf(IOException.class)
                    .hasMessageContaining("no ACLs");
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA05")
    @DisplayName("neither asking nor keeping out what the folders above give goes through a link to a folder")
    void inheritanceRefusesALink(@TempDir Path temp) throws IOException {
        Path folder = Files.createDirectory(temp.resolve("folder"));
        Path link = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, folder);

        assertThatThrownBy(() -> PinnedDirectory.keepOutInherited(link)).isInstanceOf(PathGuards.LinkException.class);
        assertThatThrownBy(() -> PinnedDirectory.keepsOutInherited(link)).isInstanceOf(PathGuards.LinkException.class);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2348")
    @DisplayName("on a host without ACLs reading the ACL of a folder is an IOException that says so, not a null view")
    void onAHostWithoutAcls(@TempDir Path temp) {
        Assumptions.assumeTrue(FilesFixtures.hostKind() != FileKind.ACL, "this host has ACLs");

        assertThatThrownBy(() -> AclAccess.read(temp)).isInstanceOf(IOException.class).hasMessageContaining("no ACLs");
    }
}
