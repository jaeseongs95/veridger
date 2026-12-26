// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.ProcessUser;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.testing.files.InMemoryFileSystem;

/** Unit tests covering POSIX and ACL branches and all exposure descriptions of {@link SecretProtection}. */
@VeridgerKind("UNIT")
class SecretProtectionBoundaryTest {

    private static UserPrincipal principal(String name) {
        return new UserPrincipal() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof UserPrincipal that && name.equals(that.getName());
            }

            @Override
            public int hashCode() {
                return name.hashCode();
            }
        };
    }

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
            });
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6399")
    @Test
    @DisplayName("posix settle accepts owner-only permissions and rejects group or other bits with mode string")
    void posixSettleChecksPermissions() throws IOException {
        FileSystemProvider provider = mock(FileSystemProvider.class);
        FileSystem fileSystem = mock(FileSystem.class);
        Path target = mock(Path.class);
        PosixFileAttributes attributes = mock(PosixFileAttributes.class);
        when(target.getFileSystem()).thenReturn(fileSystem);
        when(fileSystem.provider()).thenReturn(provider);
        when(provider.readAttributes(target, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(attributes);

        SecretProtection posix = new SecretProtection(new FileProtection.Posix());

        when(attributes.permissions()).thenReturn(Set.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        assertThatCode(() -> posix.settle(target)).doesNotThrowAnyException();

        when(attributes.permissions()).thenReturn(Set.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_READ));
        assertThatThrownBy(() -> posix.settle(target))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.LOOSE_PERMISSIONS);
                    assertThat(failure.arguments()).containsExactly(target.toString(), "rw-r-----");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6400")
    @Test
    @DisplayName("acl protection verifies owner and service entries and reports empty acl, foreign principal, and unsettled acl")
    void aclRequireOwnerOnlyAccessAndSettle() throws IOException {
        UserPrincipal owner = principal("PC\\owner");
        UserPrincipal service = principal("NT AUTHORITY\\LOCAL SERVICE");
        UserPrincipal stranger = principal("PC\\stranger");

        SecretProtection aclProtection = new SecretProtection(new FileProtection.Acl(owner, service, false));
        FileAttribute<?>[] dirAttrs = aclProtection.directoryAttributes();
        assertThat(dirAttrs).hasSize(1);
        assertThat(dirAttrs[0].name()).isEqualTo("acl:acl");
        assertThat(dirAttrs[0].value()).isEqualTo(ServicePrincipalAcl.ownerAndService(owner, service, true));

        FileAttribute<?>[] fileAttrs = aclProtection.fileAttributes();
        assertThat(fileAttrs).hasSize(1);
        assertThat(fileAttrs[0].name()).isEqualTo("acl:acl");
        assertThat(fileAttrs[0].value()).isEqualTo(ServicePrincipalAcl.ownerAndService(owner, service, false));

        FileSystemProvider provider = mock(FileSystemProvider.class);
        FileSystem fileSystem = mock(FileSystem.class);
        Path target = mock(Path.class);
        AclFileAttributeView aclView = mock(AclFileAttributeView.class);
        FileOwnerAttributeView ownerView = mock(FileOwnerAttributeView.class);
        BasicFileAttributes basicAttributes = mock(BasicFileAttributes.class);

        when(target.getFileSystem()).thenReturn(fileSystem);
        when(fileSystem.provider()).thenReturn(provider);
        when(provider.getFileAttributeView(target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(aclView);
        when(provider.getFileAttributeView(target, FileOwnerAttributeView.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(ownerView);
        when(ownerView.getOwner()).thenReturn(owner);
        when(provider.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(basicAttributes);
        when(basicAttributes.isDirectory()).thenReturn(false);

        // Private ACL with owner + service read passes
        when(aclView.getAcl()).thenReturn(ServicePrincipalAcl.ownerAndService(owner, service, false));
        assertThatCode(() -> aclProtection.requireOwnerOnlyAccess(target)).doesNotThrowAnyException();

        // Empty ACL fails with EmptyAcl description
        when(aclView.getAcl()).thenReturn(List.of());
        assertThatThrownBy(() -> aclProtection.requireOwnerOnlyAccess(target))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.LOOSE_PERMISSIONS);
                    assertThat(failure.arguments()).containsExactly(target.toString(), "an ACL without an entry");
                });

        // Foreign principal ALLOW entry fails with AclPrincipal description in both requireOwnerOnlyAccess and settle
        List<AclEntry> exposed = new ArrayList<>(ServicePrincipalAcl.ownerAndService(owner, service, false));
        exposed.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(stranger)
                .setPermissions(EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA)).build());
        when(aclView.getAcl()).thenReturn(exposed);

        assertThatThrownBy(() -> aclProtection.requireOwnerOnlyAccess(target))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.LOOSE_PERMISSIONS);
                    assertThat(failure.arguments()).containsExactly(target.toString(),
                            "an ACL that allows PC\\stranger");
                });

        assertThatThrownBy(() -> aclProtection.settle(target))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.LOOSE_PERMISSIONS);
                    assertThat(failure.arguments()).containsExactly(target.toString(),
                            "an ACL that allows PC\\stranger");
                });
    }
}
