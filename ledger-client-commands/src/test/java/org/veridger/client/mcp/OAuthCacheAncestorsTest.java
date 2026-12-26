// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccounts;

/** The decisions about the directories above the OAuth cache on an ACL file system, over plain values (no file system, no OS). */
@VeridgerKind("UNIT")
class OAuthCacheAncestorsTest {

    private static final WellKnownAccounts ACCOUNTS = account -> switch (account) {
        case SYSTEM -> "NT AUTHORITY\\SYSTEM";
        case ADMINISTRATORS -> "BUILTIN\\Administrators";
        case SERVICE -> "NT AUTHORITY\\LOCAL SERVICE";
        case EVERYONE -> "Everyone";
        case AUTHENTICATED_USERS -> "NT AUTHORITY\\Authenticated Users";
        case USERS -> "BUILTIN\\Users";
        default -> throw new IllegalArgumentException("no name in the table: " + account);
    };

    private static final UserPrincipal CURRENT = principal("PC\\me");
    private static final UserPrincipal SYSTEM = principal("NT AUTHORITY\\SYSTEM");
    private static final UserPrincipal ADMINISTRATORS = principal("BUILTIN\\Administrators");
    private static final UserPrincipal OTHER = principal("PC\\other");
    private static final UserPrincipal USERS = principal("BUILTIN\\Users");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6358")
    @Test
    @DisplayName("CLI-OAUTH-02 a home owned by the system or the administrators is as trusted as one owned by the account; one owned by another ordinary account is not")
    void ownersOfAnAncestor() throws IOException {
        assertThat(OAuthCacheAncestors.trusted(CURRENT, CURRENT, ACCOUNTS)).isTrue();
        assertThat(OAuthCacheAncestors.trusted(SYSTEM, CURRENT, ACCOUNTS)).isTrue();
        assertThat(OAuthCacheAncestors.trusted(ADMINISTRATORS, CURRENT, ACCOUNTS)).isTrue();
        assertThat(OAuthCacheAncestors.trusted(OTHER, CURRENT, ACCOUNTS)).isFalse();
        assertThat(OAuthCacheAncestors.trusted(USERS, CURRENT, ACCOUNTS)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6359")
    @Test
    @DisplayName("CLI-OAUTH-02 the usual ACL of a home (full control for the system, the administrators and the account, all inherited) lets nobody else change it")
    void usualHomeAcl() throws IOException {
        List<AclEntry> acl = List.of(allow(SYSTEM, EnumSet.allOf(AclEntryPermission.class)),
                allow(ADMINISTRATORS, EnumSet.allOf(AclEntryPermission.class)),
                allow(CURRENT, EnumSet.allOf(AclEntryPermission.class)));

        assertThat(OAuthCacheAncestors.controllingPrincipal(acl, CURRENT, ACCOUNTS)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6360")
    @Test
    @DisplayName("CLI-OAUTH-02 another account that may only read (list, traverse, read attributes) does not control an ancestor, whatever else the ACL holds")
    void readersAreHarmless() throws IOException {
        List<AclEntry> acl = List.of(allow(SYSTEM, EnumSet.allOf(AclEntryPermission.class)),
                allow(OTHER, ServicePrincipalAcl.READ_FOLDER), allow(USERS, ServicePrincipalAcl.READ_FILE));

        assertThat(OAuthCacheAncestors.controllingPrincipal(acl, CURRENT, ACCOUNTS)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6361")
    @Test
    @DisplayName("CLI-OAUTH-02 another account that may add files or folders, append, delete, delete a child, change the ACL or take ownership controls an ancestor")
    void everyControlRightIsRefused() throws IOException {
        for (AclEntryPermission right : OAuthCacheAncestors.CONTROL) {
            List<AclEntry> acl = List.of(allow(CURRENT, EnumSet.allOf(AclEntryPermission.class)),
                    allow(OTHER, EnumSet.of(AclEntryPermission.READ_DATA, right)));

            assertThat(OAuthCacheAncestors.controllingPrincipal(acl, CURRENT, ACCOUNTS)).as("%s", right)
                    .contains(OTHER);
        }
        assertThat(OAuthCacheAncestors.CONTROL).containsExactlyInAnyOrder(AclEntryPermission.WRITE_DATA,
                AclEntryPermission.APPEND_DATA, AclEntryPermission.DELETE, AclEntryPermission.DELETE_CHILD,
                AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6362")
    @Test
    @DisplayName("CLI-OAUTH-02 an entry that only applies to what is inherited below, and a DENY entry, grant nothing on the ancestor itself")
    void inheritOnlyAndDenyEntriesAreIgnored() throws IOException {
        AclEntry inheritOnly = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(OTHER)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.INHERIT_ONLY, AclEntryFlag.FILE_INHERIT).build();
        AclEntry deny = AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(OTHER)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();

        assertThat(OAuthCacheAncestors.controllingPrincipal(List.of(inheritOnly, deny), CURRENT, ACCOUNTS)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6363")
    @Test
    @DisplayName("CLI-OAUTH-02 a link, a junction or another reparse point, and a file are not a plain directory")
    void onlyARealDirectoryIsPlain() {
        assertThat(OAuthCacheAncestors.plainDirectory(attributes(true, false, false))).isTrue();
        assertThat(OAuthCacheAncestors.plainDirectory(attributes(true, true, false))).isFalse();
        assertThat(OAuthCacheAncestors.plainDirectory(attributes(true, false, true))).isFalse();
        assertThat(OAuthCacheAncestors.plainDirectory(attributes(false, false, false))).isFalse();
    }

    private static AclEntry allow(UserPrincipal who, Set<AclEntryPermission> permissions) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who)
                .setPermissions(permissions)
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build();
    }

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

            @Override
            public String toString() {
                return name;
            }
        };
    }

    private static BasicFileAttributes attributes(boolean directory, boolean symbolicLink, boolean other) {
        return new BasicFileAttributes() {
            @Override
            public FileTime lastModifiedTime() {
                return FileTime.fromMillis(0);
            }

            @Override
            public FileTime lastAccessTime() {
                return FileTime.fromMillis(0);
            }

            @Override
            public FileTime creationTime() {
                return FileTime.fromMillis(0);
            }

            @Override
            public boolean isRegularFile() {
                return !directory && !symbolicLink && !other;
            }

            @Override
            public boolean isDirectory() {
                return directory && !symbolicLink;
            }

            @Override
            public boolean isSymbolicLink() {
                return symbolicLink;
            }

            @Override
            public boolean isOther() {
                return other;
            }

            @Override
            public long size() {
                return 0;
            }

            @Override
            public @Nullable Object fileKey() {
                return null;
            }
        };
    }
}
