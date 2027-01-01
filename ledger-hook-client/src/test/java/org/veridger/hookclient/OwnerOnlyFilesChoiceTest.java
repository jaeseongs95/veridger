// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.testing.files.InMemoryFileSystem;

/**
 * the protection of the state folder is the choice of {@code ledger-files} ({@link FileProtection#select}), not a
 * copy of it: POSIX permissions where the volume of the folder has them, an ACL of the account where it has ACLs (and no account is
 * asked for before), the protection of the user profile where it has neither. Each kind of volume lives in memory and is tested on
 * every host.
 */
@VeridgerKind("UNIT")
class OwnerOnlyFilesChoiceTest {

    private static final InMemoryFileSystem.Account OWNER = new InMemoryFileSystem.Account("DOMAIN\\owner");

    /** A file system whose volume has {@code views}, while its own views are the other way round, with a {@code /state} folder. */
    private static InMemoryFileSystem fileSystemOn(Set<String> views) {
        Set<String> fileSystemViews = views.contains("posix") ? InMemoryFileSystem.ACL : InMemoryFileSystem.POSIX;
        InMemoryFileSystem files = new InMemoryFileSystem(fileSystemViews).withStoreViews(views).withUser(OWNER.getName());
        files.add(files.path("/state"), true);
        return files;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2479")
    @Test
    @DisplayName("a volume with POSIX permissions gets the POSIX protection, and no account is needed (none given, or an unknown one)")
    void posixPermissionsGetThePosixProtection() throws IOException {
        try (InMemoryFileSystem files = fileSystemOn(InMemoryFileSystem.POSIX)) {
            Path folder = files.path("/state");
            assertThat(OwnerOnlyFiles.forFolder(folder, OWNER.getName()).protection())
                    .isInstanceOf(FileProtection.Posix.class);
            assertThat(OwnerOnlyFiles.forFolder(folder, null).protection())
                    .isInstanceOf(FileProtection.Posix.class);
            assertThat(OwnerOnlyFiles.forFolder(folder, "nobody").protection())
                    .isInstanceOf(FileProtection.Posix.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2478")
    @Test
    @DisplayName("a volume with ACLs gets the ACL protection of the account that owns the state folder")
    void aclsGetTheAclOfTheAccount() throws IOException {
        FileProtection protection;
        try (InMemoryFileSystem files = fileSystemOn(InMemoryFileSystem.ACL)) {
            protection = OwnerOnlyFiles.forFolder(files.path("/state"), OWNER.getName()).protection();
        }

        assertThat(protection).isInstanceOfSatisfying(FileProtection.Acl.class, acl -> {
            assertThat(acl.owner()).isEqualTo(OWNER);
            assertThat(acl.readers()).isEmpty();
            assertThat(acl.allowAdministrativeReads()).isFalse();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2480")
    @Test
    @DisplayName("a volume with ACLs refuses a state folder whose owning account is not given or not known to it")
    void aclsRefuseAnUnknownAccount() {
        try (InMemoryFileSystem files = fileSystemOn(InMemoryFileSystem.ACL)) {
            Path windows = files.path("/state");
            assertThatThrownBy(() -> OwnerOnlyFiles.forFolder(windows, null)).isInstanceOf(IOException.class)
                    .hasMessageContaining("not known");
            assertThatThrownBy(() -> OwnerOnlyFiles.forFolder(windows, " ")).isInstanceOf(IOException.class)
                    .hasMessageContaining("not known");
            assertThatThrownBy(() -> OwnerOnlyFiles.forFolder(windows, "nobody"))
                    .isInstanceOf(UserPrincipalNotFoundException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2481")
    @Test
    @DisplayName("a volume with neither view leaves the protection of the user profile, and no account is asked for")
    void neitherViewLeavesTheProfile() throws IOException {
        try (InMemoryFileSystem files = fileSystemOn(InMemoryFileSystem.DOS_ONLY)) {
            Path folder = files.path("/state");
            assertThat(OwnerOnlyFiles.forFolder(folder, null).protection())
                    .isInstanceOf(FileProtection.Unprotected.class);
            assertThat(OwnerOnlyFiles.forFolder(folder, "nobody").protection())
                    .isInstanceOf(FileProtection.Unprotected.class);
        }
    }
}
