// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.io.IOException;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.PathGuards;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccounts;

/**
 * What the OAuth cache requires of the directories above it on an ACL file system: the home and the {@code .veridger} folder.
 * Their permissions are not the permissions of the private folder, and they need not be: the home is often owned by the system
 * and carries inherited entries for the system and the administrators. What matters is that no other ordinary account can add
 * to, delete from, rename in or re-permission them, because such an account could replace the private folder below with its own.
 * The system and the administrators can already do anything to the account's files, so they are trusted, as is the account of
 * this process. Pure decisions over the attributes of the file system; the caller reads them.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OAuthCacheAncestors {

    /** Rights that let a principal put another folder where the private one is, or change who may do so. */
    static final Set<AclEntryPermission> CONTROL = Collections.unmodifiableSet(EnumSet.of(
            AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA, AclEntryPermission.DELETE,
            AclEntryPermission.DELETE_CHILD, AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER));

    /** A real directory: neither a symbolic link nor a junction or another reparse point (reported as "other"). */
    static boolean plainDirectory(BasicFileAttributes attributes) {
        return attributes.isDirectory() && !PathGuards.isLinkOrReparse(attributes);
    }

    /** The account of this process, the system and the administrators may own an ancestor. */
    static boolean trusted(UserPrincipal principal, UserPrincipal current, WellKnownAccounts accounts)
            throws IOException {
        return Objects.equals(principal, current) || ServicePrincipalAcl.isAdministrative(principal, accounts);
    }

    /**
     * The first principal, other than a trusted one, that an ALLOW entry lets control the directory. Entries that only apply to
     * what is inherited below ({@link AclEntryFlag#INHERIT_ONLY}) and DENY entries grant nothing here.
     */
    static Optional<UserPrincipal> controllingPrincipal(List<AclEntry> acl, UserPrincipal current,
            WellKnownAccounts accounts) throws IOException {
        for (AclEntry entry : acl) {
            if (entry.type() != AclEntryType.ALLOW || entry.flags().contains(AclEntryFlag.INHERIT_ONLY)
                    || Collections.disjoint(entry.permissions(), CONTROL)) {
                continue;
            }
            if (!trusted(entry.principal(), current, accounts)) {
                return Optional.of(entry.principal());
            }
        }
        return Optional.empty();
    }
}
