// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;
import org.veridger.hook.keys.HostKeyException.Reason;
import org.veridger.testing.BroadAccess;

/**
 * HK-035: {@link Protection} delegates directly to {@link FileProtection}, chosen by the attribute views of the file system
 * rather than the operating system name, and maps any exposure to {@link Reason#TOO_OPEN}.
 */
@VeridgerKind("UNIT")
class ProtectionTest {

    private static final String USER = ProcessAccount.name().orElse("");

    /** The temporary folder of the host, whose volume decides the protection in these tests. */
    private static final Path HOST_FOLDER = Path.of(System.getProperty("java.io.tmpdir"));

    private static boolean has(String view) {
        try {
            return Files.getFileStore(HOST_FOLDER).supportsFileAttributeView(view);
        } catch (IOException unknown) {
            throw new UncheckedIOException(unknown);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1958")
    @Test
    @DisplayName("HK-035 the protection follows the attribute view of the file system: ACL entries, POSIX modes, or nothing")
    void chosenByTheView() throws IOException {
        Protection protection = Protection.of(HOST_FOLDER, USER);
        if (has("posix")) {
            assertThat(protection.delegate()).isInstanceOf(FileProtection.Posix.class);
        } else if (has("acl")) {
            assertThat(protection.delegate()).isInstanceOf(FileProtection.Acl.class);
        } else {
            assertThat(protection.delegate()).isInstanceOf(FileProtection.Unprotected.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1957")
    @Test
    @DisplayName("HK-035 a file system with ACLs needs the account name for the ACL entry: none given is OWNER_UNKNOWN")
    void aclNeedsTheAccount() {
        Assumptions.assumeTrue(has("acl") && !has("posix"), "NOT_RUN: the default file system is not ACL-only");
        for (String none : new @Nullable String[] { null, "", "  " }) {
            assertThatThrownBy(() -> Protection.of(HOST_FOLDER, none)).isInstanceOfSatisfying(
                    HostKeyException.class, refused -> assertThat(refused.reason()).isEqualTo(Reason.OWNER_UNKNOWN));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1956")
    @Test
    @DisplayName("HK-035 a file system with neither view sets nothing and judges nothing: the default protection of the user profile applies")
    void unprotectedSetsAndJudgesNothing(@TempDir Path folder) throws IOException {
        Protection unprotected = new Protection(new FileProtection.Unprotected());
        assertThat(unprotected.folderAttributes()).isEmpty();
        assertThat(unprotected.fileAttributes()).isEmpty();
        unprotected.requireOwnerOnly(folder);
        unprotected.settle(folder);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1955")
    @Test
    @DisplayName("HK-035 a folder and a file created with the protection of this file system are owner-only, and the check of the protection agrees; a path that others can reach is TOO_OPEN")
    void createdPathsAreOwnerOnly(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(has("acl") || has("posix"), "NOT_RUN: the default file system has neither view");
        Protection protection = Protection.of(temp, USER);
        Path folder = Files.createDirectory(temp.resolve("owner-only"), protection.folderAttributes());
        protection.settle(folder);
        Path file = Files.createFile(folder.resolve("a.key"), protection.fileAttributes());
        protection.settle(file);
        protection.requireOwnerOnly(folder);
        protection.requireOwnerOnly(file);

        Path open = Files.createDirectory(temp.resolve("open"));
        BroadAccess.open(open);
        assertThatThrownBy(() -> protection.requireOwnerOnly(open)).isInstanceOfSatisfying(HostKeyException.class,
                refused -> assertThat(refused.reason()).isEqualTo(Reason.TOO_OPEN));
        // what the hook has just created is made owner-only again (ACL: replaced) or refused (POSIX modes are never repaired)
        if (protection.delegate() instanceof FileProtection.Acl) {
            protection.settle(open);
            protection.requireOwnerOnly(open);
        } else {
            assertThatThrownBy(() -> protection.settle(open)).isInstanceOfSatisfying(HostKeyException.class,
                    refused -> assertThat(refused.reason()).isEqualTo(Reason.TOO_OPEN));
        }
    }
}
