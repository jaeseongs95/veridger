// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.jspecify.annotations.NullUnmarked;

/**
 * Whether a file or a folder that is already there can be used as one's own: it belongs to the account of this process and no other
 * account can change it. That others may read it is not looked at here; what must be secret is made owner-only when it is created
 * ({@link FileProtection}).
 *
 * <p>Where there are ACLs, the system and the group of the administrators count as the account itself: a program that runs with the
 * rights of an administrator leaves files that belong to the group, folders inherit entries for both, and both can take any file.
 * On a volume with neither POSIX permissions nor ACLs there is nothing to compare, so only links are refused.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OwnedPath {

    private static final String FOREIGN = "it does not belong to the account that runs this program";
    private static final String OPEN = "another account can change it";

    /**
     * Refuses {@code path} when it is a link or a reparse point ({@link PathGuards.LinkException}), belongs to another account or
     * can be changed by one ({@link FileSystemException} with the reason).
     *
     * @throws java.nio.file.NoSuchFileException when there is nothing at the path
     */
    public static void require(Path path) throws IOException {
        require(path, Set.of());
    }

    /**
     * As {@link #require(Path)}, and where there are ACLs the accounts of {@code alsoOwn} count as the account itself too. With
     * POSIX permissions they count for nothing.
     */
    public static void require(Path path, Set<UserPrincipal> alsoOwn) throws IOException {
        require(path, ProcessAccount.name().orElse(null), alsoOwn, null);
    }

    /**
     * As {@link #require(Path)} for the process of {@code account} ({@code null}: not known) on a host with these well-known
     * accounts ({@code null}: the ones of this host, which are asked for only when another account has a right).
     */
    static void require(Path path, @Nullable String account, @Nullable WellKnownAccounts accounts) throws IOException {
        require(path, account, Set.of(), accounts);
    }

    private static void require(Path path, @Nullable String account, Set<UserPrincipal> alsoOwn,
            @Nullable WellKnownAccounts accounts) throws IOException {
        PathGuards.requireNotLink(path);
        // the views are asked first: the volume, which costs more to look up, is of interest only when something speaks against
        // the path (a volume without permissions and ACLs answers with made-up ones)
        String reason = refusal(path, account, alsoOwn, accounts);
        if (reason != null && FileKind.of(path) != FileKind.OTHER) {
            throw new FileSystemException(path.toString(), null, reason);
        }
    }

    /**
     * Refuses {@code path}, which is no link, when it belongs to another account than {@code account} ({@link FileSystemException}):
     * the part of {@link #require(Path)} for a path whose modes or ACL the caller judges or replaces itself. An owner can always
     * take back what is replaced.
     */
    static void requireOwner(Path path, @Nullable String account, @Nullable WellKnownAccounts accounts) throws IOException {
        PosixFileAttributeView posix = posixView(path);
        AclFileAttributeView acl = posix == null ? aclView(path) : null;
        if (posix != null && !Objects.equals(account, posix.readAttributes().owner().getName())
                || acl != null && !new Changers(account, Set.of(), accounts).include(acl.getOwner())) {
            throw new FileSystemException(path.toString(), null, FOREIGN);
        }
    }

    private static @Nullable String refusal(Path path, @Nullable String account, Set<UserPrincipal> alsoOwn,
            @Nullable WellKnownAccounts accounts) throws IOException {
        PosixFileAttributeView posix = posixView(path);
        if (posix != null) {
            PosixFileAttributes attributes = posix.readAttributes();
            if (!Objects.equals(account, attributes.owner().getName())) {
                return FOREIGN;
            }
            Set<PosixFilePermission> mode = attributes.permissions();
            return mode.contains(PosixFilePermission.GROUP_WRITE) || mode.contains(PosixFilePermission.OTHERS_WRITE) ? OPEN : null;
        }
        AclFileAttributeView acl = aclView(path);
        if (acl == null) {
            return null;
        }
        Changers changers = new Changers(account, alsoOwn, accounts);
        if (!changers.include(acl.getOwner())) {
            return FOREIGN;
        }
        return FileProtection.exposureOf(acl.getAcl(), changers).isPresent() ? OPEN : null;
    }

    /**
     * The accounts that may change the path; every other one may read it. (A record and no lambda, because the light hook client
     * comes through here on every call of a host and a lambda costs its bootstrap.)
     */
    private record Changers(@Nullable String account, Set<UserPrincipal> alsoOwn, @Nullable WellKnownAccounts accounts)
            implements FileProtection.Allowance {

        boolean include(UserPrincipal principal) throws IOException {
            return Objects.equals(account, principal.getName()) || alsoOwn.contains(principal) || (accounts == null
                    ? ServicePrincipalAcl.isAdministrative(principal)
                    : ServicePrincipalAcl.isAdministrative(principal, accounts));
        }

        @Override
        public Set<AclEntryPermission> of(UserPrincipal principal) throws IOException {
            return include(principal) ? EnumSet.allOf(AclEntryPermission.class) : ServicePrincipalAcl.READ_FOLDER;
        }
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView posixView(Path path) {
        return Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }

    @NullUnmarked
    private static @Nullable AclFileAttributeView aclView(Path path) {
        return Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }
}
