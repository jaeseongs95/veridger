// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.files.ServiceRole;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.testing.files.InMemoryFileSystem;

/** Unit tests covering POSIX and ACL branches and all exposure descriptions of {@link SecretProtection}. */
@VeridgerKind("UNIT")
class SecretProtectionBoundaryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6398")
    @Test
    @DisplayName("selects posix protection when the volume supports the posix view and exposes owner-only attributes")
    void selectsPosixProtectionAndAttributes() throws IOException {
        SecretProtection chosen;
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic", "posix"))) {
            Path directory = files.path("/secrets");
            files.add(directory, true);

            chosen = SecretProtection.of(directory, _ -> {
                throw new AssertionError("ProcessUser must not be queried on POSIX file systems");
            }, Set.of(ServiceRole.MCP));
        }

        assertThat(chosen.delegate()).isInstanceOf(FileProtection.Posix.class);
        FileAttribute<?>[] dirAttrs = chosen.directoryAttributes();
        assertThat(dirAttrs).hasSize(1);
        assertThat(dirAttrs[0].name()).isEqualTo("posix:permissions");
        assertThat(dirAttrs[0].value()).isEqualTo(FileProtection.Posix.DIRECTORY_MODE);

        FileAttribute<?>[] fileAttrs = chosen.fileAttributes();
        assertThat(fileAttrs).hasSize(1);
        assertThat(fileAttrs[0].name()).isEqualTo("posix:permissions");
        assertThat(fileAttrs[0].value()).isEqualTo(FileProtection.Posix.FILE_MODE);
    }

    private static void assertLoose(ThrowingCallable check, Path target, String open) {
        assertThatThrownBy(check).isInstanceOfSatisfying(FailureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ServerErrorCode.LOOSE_PERMISSIONS);
            assertThat(failure.arguments()).containsExactly(target.toString(), open);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6399")
    @Test
    @DisplayName("posix settle accepts owner-only permissions and rejects group or other bits with mode string")
    void posixSettleChecksPermissions() {
        SecretProtection posix = new SecretProtection(new FileProtection.Posix());
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            Path target = files.path("/secret");
            InMemoryFileSystem.Node secret = files.add(target, false);

            secret.permissions = PosixFilePermissions.fromString("rw-------");
            assertThatCode(() -> posix.settle(target)).doesNotThrowAnyException();

            secret.permissions = PosixFilePermissions.fromString("rw-r-----");
            assertLoose(() -> posix.settle(target), target, "rw-r-----");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6400")
    @Test
    @DisplayName("acl protection accepts the entries of owner and service, reports an empty acl and a foreign principal, and settling closes such an acl or refuses the file when it stays open")
    void aclRequireOwnerOnlyAccessAndSettle() throws IOException {
        UserPrincipal owner = new InMemoryFileSystem.Account("PC\\owner");
        UserPrincipal service = new InMemoryFileSystem.Account("NT AUTHORITY\\LOCAL SERVICE");
        UserPrincipal stranger = new InMemoryFileSystem.Account("PC\\stranger");
        List<AclEntry> closed = ServicePrincipalAcl.ownerAndService(owner, service, false);

        SecretProtection aclProtection = new SecretProtection(new FileProtection.Acl(owner, Set.of(service), false));
        assertThat(aclProtection.directoryAttributes()).singleElement().satisfies(attribute -> {
            assertThat(attribute.name()).isEqualTo("acl:acl");
            assertThat(attribute.value()).isEqualTo(ServicePrincipalAcl.ownerAndService(owner, service, true));
        });
        assertThat(aclProtection.fileAttributes()).singleElement().satisfies(attribute -> {
            assertThat(attribute.name()).isEqualTo("acl:acl");
            assertThat(attribute.value()).isEqualTo(closed);
        });

        List<AclEntry> exposed = new ArrayList<>(closed);
        exposed.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(stranger)
                .setPermissions(EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA)).build());
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL)) {
            Path target = files.path("/secret");
            InMemoryFileSystem.Node secret = files.add(target, false);
            secret.owner = owner;

            secret.acl = closed;
            assertThatCode(() -> aclProtection.requireOwnerOnlyAccess(target)).doesNotThrowAnyException();

            secret.acl = List.of();
            assertLoose(() -> aclProtection.requireOwnerOnlyAccess(target), target, "an ACL without an entry");

            secret.acl = exposed;
            assertLoose(() -> aclProtection.requireOwnerOnlyAccess(target), target, "an ACL that allows PC\\stranger");

            aclProtection.settle(target);
            assertThat(secret.acl).isEqualTo(closed);

            files.withPersistentExposure("PC\\stranger");
            assertLoose(() -> aclProtection.settle(target), target, "an ACL that allows PC\\stranger");
        }
    }
}
