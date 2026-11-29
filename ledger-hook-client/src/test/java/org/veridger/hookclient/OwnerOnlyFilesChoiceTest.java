// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.files.FileProtection;

/**
 * R9-D0091 (D-0045): the protection of the state folder is the choice of {@code ledger-files} ({@link FileProtection#select}), not a
 * copy of it: POSIX permissions where the file system has them, an ACL of the account where it has ACLs (and no account is asked for
 * before), the protection of the user profile where it has neither. Each kind is made of the file system of the host and tested on
 * every host.
 */
class OwnerOnlyFilesChoiceTest {

    private record Account(String name) implements UserPrincipal {

        @Override
        public String getName() {
            return name;
        }
    }

    private static final Account OWNER = new Account("DOMAIN\\owner");

    private static FileSystem system(Set<String> views) {
        return new ViewsFileSystem(FileSystems.getDefault(), views, Map.of(OWNER.getName(), OWNER));
    }

    @Test
    @DisplayName("R9-D0091 a file system with POSIX permissions gets the POSIX protection, and no account is needed (none given, or an unknown one)")
    void posixPermissionsGetThePosixProtection() throws IOException {
        assertThat(OwnerOnlyFiles.forFileSystem(system(ViewsFileSystem.LINUX), OWNER.getName()).protection())
                .isInstanceOf(FileProtection.Posix.class);
        assertThat(OwnerOnlyFiles.forFileSystem(system(ViewsFileSystem.LINUX), null).protection())
                .isInstanceOf(FileProtection.Posix.class);
        assertThat(OwnerOnlyFiles.forFileSystem(system(ViewsFileSystem.LINUX), "nobody").protection())
                .isInstanceOf(FileProtection.Posix.class);
    }

    @Test
    @DisplayName("R9-D0091 a file system with ACLs gets the ACL protection of the account that owns the state folder")
    void aclsGetTheAclOfTheAccount() throws IOException {
        FileProtection protection = OwnerOnlyFiles.forFileSystem(system(ViewsFileSystem.WINDOWS), OWNER.getName()).protection();

        assertThat(protection).isInstanceOfSatisfying(FileProtection.Acl.class, acl -> {
            assertThat(acl.owner()).isEqualTo(OWNER);
            assertThat(acl.reader()).isNull();
            assertThat(acl.allowAdministrativeReads()).isFalse();
        });
    }

    @Test
    @DisplayName("R9-D0091 a file system with ACLs refuses a state folder whose owning account is not given or not known to it")
    void aclsRefuseAnUnknownAccount() {
        FileSystem windows = system(ViewsFileSystem.WINDOWS);

        assertThatThrownBy(() -> OwnerOnlyFiles.forFileSystem(windows, null)).isInstanceOf(IOException.class)
                .hasMessageContaining("not known");
        assertThatThrownBy(() -> OwnerOnlyFiles.forFileSystem(windows, " ")).isInstanceOf(IOException.class)
                .hasMessageContaining("not known");
        assertThatThrownBy(() -> OwnerOnlyFiles.forFileSystem(windows, "nobody"))
                .isInstanceOf(UserPrincipalNotFoundException.class);
    }

    @Test
    @DisplayName("R9-D0091 a file system with neither view leaves the protection of the user profile, and no account is asked for")
    void neitherViewLeavesTheProfile() throws IOException {
        assertThat(OwnerOnlyFiles.forFileSystem(system(ViewsFileSystem.NEITHER), null).protection())
                .isInstanceOf(FileProtection.Unprotected.class);
        assertThat(OwnerOnlyFiles.forFileSystem(system(ViewsFileSystem.NEITHER), "nobody").protection())
                .isInstanceOf(FileProtection.Unprotected.class);
    }
}
