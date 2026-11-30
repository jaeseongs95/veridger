// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;
import org.veridger.hook.keys.HostKeyException.Reason;

/**
 * HK-035 (the choice of the protection): {@link Protection} is chosen by the attribute views of the file system, never by the
 * name of the operating system, and what the hook creates through it is owner-only. The POSIX and the ACL cases run where
 * the default file system has that view; the case of a file system with neither is the {@code Unprotected} record, which
 * sets and checks nothing.
 */
class ProtectionTest {

    private static final String USER = ProcessAccount.name().orElse("");

    private static boolean has(String view) {
        return FileSystems.getDefault().supportedFileAttributeViews().contains(view);
    }

    @Test
    @DisplayName("HK-035 the protection follows the attribute view of the file system: ACL entries, POSIX modes, or nothing")
    void chosenByTheView() throws IOException {
        Protection protection = Protection.of(FileSystems.getDefault(), USER);
        if (has("acl")) {
            assertThat(protection).isInstanceOf(Protection.Acl.class);
        } else if (has("posix")) {
            assertThat(protection).isInstanceOf(Protection.Posix.class);
        } else {
            assertThat(protection).isInstanceOf(Protection.Unprotected.class);
        }
    }

    @Test
    @DisplayName("HK-035 a file system with ACLs needs the account name for the ACL entry: none given is OWNER_UNKNOWN")
    void aclNeedsTheAccount() {
        Assumptions.assumeTrue(has("acl"), "NOT_RUN: the default file system has no ACL attribute view");
        for (String none : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> Protection.of(FileSystems.getDefault(), none)).isInstanceOfSatisfying(
                    HostKeyException.class, refused -> assertThat(refused.reason()).isEqualTo(Reason.OWNER_UNKNOWN));
        }
    }

    @Test
    @DisplayName("HK-035 a file system with neither view sets nothing and judges nothing: the default protection of the user profile applies")
    void unprotectedSetsAndJudgesNothing(@TempDir Path folder) throws IOException {
        Protection unprotected = new Protection.Unprotected();
        assertThat(unprotected.folderAttributes()).isEmpty();
        assertThat(unprotected.fileAttributes()).isEmpty();
        unprotected.requireOwnerOnly(folder);
        unprotected.settle(folder);
    }

    @Test
    @DisplayName("HK-035 a folder and a file created with the protection of this file system are owner-only, and the check of the protection agrees; a path that others can reach is TOO_OPEN")
    void createdPathsAreOwnerOnly(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(has("acl") || has("posix"), "NOT_RUN: the default file system has neither view");
        Protection protection = Protection.of(FileSystems.getDefault(), USER);
        Path folder = Files.createDirectory(temp.resolve("owner-only"), protection.folderAttributes());
        protection.settle(folder);
        Path file = Files.createFile(folder.resolve("a.key"), protection.fileAttributes());
        protection.settle(file);
        protection.requireOwnerOnly(folder);
        protection.requireOwnerOnly(file);

        Path open = Files.createDirectory(temp.resolve("open"));
        org.veridger.testing.BroadAccess.open(open);
        assertThatThrownBy(() -> protection.requireOwnerOnly(open)).isInstanceOfSatisfying(HostKeyException.class,
                refused -> assertThat(refused.reason()).isEqualTo(Reason.TOO_OPEN));
        // what the hook has just created is made owner-only again (ACL: replaced) or refused (POSIX modes are never repaired)
        if (protection instanceof Protection.Acl) {
            protection.settle(open);
            protection.requireOwnerOnly(open);
        } else {
            assertThatThrownBy(() -> protection.settle(open)).isInstanceOfSatisfying(HostKeyException.class,
                    refused -> assertThat(refused.reason()).isEqualTo(Reason.TOO_OPEN));
        }
    }
}
