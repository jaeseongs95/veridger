// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.files.FilesFixtures.OTHER;
import static org.veridger.files.FilesFixtures.OWNER;
import static org.veridger.files.FilesFixtures.allow;
import static org.veridger.files.FilesFixtures.fullControl;

import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.files.InMemoryFileSystem;
import org.veridger.testing.files.InMemoryFileSystem.Account;
import org.veridger.testing.files.InMemoryFileSystem.Node;

/** A path that is already there is used only when it is the account's own and no other account can change it. */
@VeridgerKind("UNIT")
class OwnedPathTest {

    private static final Account ADMINISTRATORS = new Account("HOST\\Administrators");
    private static final Account SYSTEM = new Account("HOST\\System");
    private static final WellKnownAccounts HOST = account -> switch (account) {
        case SYSTEM -> SYSTEM.name();
        case ADMINISTRATORS -> ADMINISTRATORS.name();
        default -> throw new IllegalArgumentException("not asked for: " + account);
    };

    private final InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
    private final InMemoryFileSystem acl = new InMemoryFileSystem(InMemoryFileSystem.ACL);

    private static Node owned(InMemoryFileSystem files, Path path, UserPrincipal owner) {
        Node node = files.add(path, true);
        node.owner = owner;
        return node;
    }

    private static void assertRefused(ThrowingCallable check, String reason) {
        assertThatThrownBy(check).isInstanceOf(FileSystemException.class).hasMessageContaining(reason);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7940")
    @ParameterizedTest
    @ValueSource(strings = {"rwx------", "rwxr-xr-x"})
    @DisplayName("POSIX: a path of the account that others can at most read is accepted")
    void anOwnPathWithAModeIsAccepted(String mode) {
        Path path = posix.path("/state");
        owned(posix, path, OWNER).permissions = PosixFilePermissions.fromString(mode);

        assertThatCode(() -> OwnedPath.require(path, OWNER.name(), HOST)).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7941")
    @ParameterizedTest
    @ValueSource(strings = {"rwx-w----", "rwx----w-"})
    @DisplayName("POSIX: a path that the group or others can write to is refused")
    void aModeThatLetsOthersWriteIsRefused(String mode) {
        Path path = posix.path("/state");
        owned(posix, path, OWNER).permissions = PosixFilePermissions.fromString(mode);

        assertRefused(() -> OwnedPath.require(path, OWNER.name(), HOST), "another account can change it");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7942")
    @Test
    @DisplayName("POSIX: a path of another account is refused, however closed it is")
    void aForeignPathWithAModeIsRefused() {
        Path path = posix.path("/state");
        owned(posix, path, OTHER).permissions = PosixFilePermissions.fromString("rwx------");

        assertRefused(() -> OwnedPath.require(path, OWNER.name(), HOST), "does not belong to the account");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7943")
    @Test
    @DisplayName("ACL: a path of the account is accepted when another account can only read it, and when the system and the "
            + "administrators can do everything")
    void anOwnPathWithAnAclIsAccepted() {
        Path path = acl.path("/state");
        owned(acl, path, OWNER).acl.addAll(List.of(fullControl(OWNER), fullControl(SYSTEM), fullControl(ADMINISTRATORS),
                allow(OTHER, ServicePrincipalAcl.READ_FOLDER)));

        assertThatCode(() -> OwnedPath.require(path, OWNER.name(), HOST)).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7944")
    @Test
    @DisplayName("ACL: a path that belongs to the group of the administrators is accepted, as a program with their rights leaves it")
    void aPathOfTheAdministratorsIsAccepted() {
        Path path = acl.path("/state");
        owned(acl, path, ADMINISTRATORS).acl.add(fullControl(OWNER));

        assertThatCode(() -> OwnedPath.require(path, OWNER.name(), HOST)).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7945")
    @ParameterizedTest
    @EnumSource(value = AclEntryPermission.class,
            names = {"WRITE_DATA", "APPEND_DATA", "DELETE", "DELETE_CHILD", "WRITE_ACL", "WRITE_OWNER"})
    @DisplayName("ACL: a path that another account can change in any way is refused")
    void anEntryThatLetsAnotherAccountChangeItIsRefused(AclEntryPermission permission) {
        Path path = acl.path("/state");
        owned(acl, path, OWNER).acl.addAll(List.of(fullControl(OWNER), allow(OTHER, EnumSet.of(permission))));

        assertRefused(() -> OwnedPath.require(path, OWNER.name(), HOST), "another account can change it");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7946")
    @Test
    @DisplayName("ACL: a path of another account is refused, although its entries name the account of the program only")
    void aForeignPathWithAnAclIsRefused() {
        Path path = acl.path("/state");
        owned(acl, path, OTHER).acl.add(fullControl(OWNER));

        assertRefused(() -> OwnedPath.require(path, OWNER.name(), HOST), "does not belong to the account");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7947")
    @Test
    @DisplayName("where the account of the program is not known, no path counts as its own")
    void withoutAnAccountNothingIsOwn() {
        Path path = posix.path("/state");
        owned(posix, path, OWNER);

        assertRefused(() -> OwnedPath.require(path, null, HOST), "does not belong to the account");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7948")
    @Test
    @DisplayName("a link and a reparse point are refused as such, and a path that is not there is told as missing")
    void aLinkIsRefusedAndAMissingPathIsMissing() {
        Path link = posix.path("/link");
        owned(posix, link, OWNER).link = true;
        Path junction = acl.path("/junction");
        owned(acl, junction, OWNER).other = true;

        assertThatThrownBy(() -> OwnedPath.require(link, OWNER.name(), HOST)).isInstanceOf(PathGuards.LinkException.class);
        assertThatThrownBy(() -> OwnedPath.require(junction, OWNER.name(), HOST)).isInstanceOf(PathGuards.LinkException.class);
        assertThatThrownBy(() -> OwnedPath.require(posix.path("/absent"), OWNER.name(), HOST)).isInstanceOf(NoSuchFileException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWB07")
    @Test
    @DisplayName("ACL: a path of an account that the caller counts as its own is accepted, with all that it may do")
    void anAccountThatCountsAsOnesOwnIsAccepted() {
        Path path = acl.path("/state");
        owned(acl, path, OTHER).acl.add(fullControl(OTHER));

        assertThatCode(() -> OwnedPath.require(path, Set.of(OTHER))).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7949")
    @Test
    @DisplayName("on a volume without permissions and ACLs, which answers with made-up ones or none, a path is accepted")
    void aVolumeWithoutProtectionIsAccepted() {
        InMemoryFileSystem stick = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic"));
        Path madeUp = stick.path("/state");
        owned(stick, madeUp, OTHER);
        InMemoryFileSystem plain = new InMemoryFileSystem(FileSystemWithViews.NEITHER);
        Path none = plain.path("/state");
        owned(plain, none, OTHER);

        assertThatCode(() -> OwnedPath.require(madeUp, OWNER.name(), HOST)).doesNotThrowAnyException();
        assertThatCode(() -> OwnedPath.require(none, OWNER.name(), HOST)).doesNotThrowAnyException();
    }
}
