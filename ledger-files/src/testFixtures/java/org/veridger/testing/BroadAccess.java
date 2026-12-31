// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.jspecify.annotations.NullUnmarked;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;

/**
 * Test fixture for secret-file access tests: creates files or folders reachable by other accounts and verifies owner-only or
 * owner-and-service protection using file-system attribute views and locale-independent well-known SID lookups
 * ({@link WellKnownAccounts}, {@link ProcessAccount}, {@link ServicePrincipalAcl}), with no hardcoded English Windows account
 * names.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class BroadAccess {

    private static final List<WellKnownAccount> BROAD_ACCOUNTS = List.of(
            WellKnownAccount.AUTHENTICATED_USERS, WellKnownAccount.USERS, WellKnownAccount.EVERYONE);

    /** True when the file system has the POSIX view or the ACL view for the path. */
    public static boolean supported(Path path) {
        return findPosixView(path) != null
                || findAclView(path) != null;
    }

    /** Lets other accounts read (and for a folder enter) the file or folder. */
    public static void open(Path path) {
        try {
            boolean directory = Files.isDirectory(path);
            PosixFileAttributeView posix = findPosixView(path);
            if (posix != null) {
                Set<PosixFilePermission> mode = new HashSet<>(posix.readAttributes().permissions());
                mode.addAll(PosixFilePermissions.fromString(directory ? "rwxrwxrwx" : "rw-rw-rw-"));
                posix.setPermissions(mode);
                return;
            }
            AclFileAttributeView acl = findAclView(path);
            if (acl == null) {
                throw new IllegalStateException("the file system of " + path + " has neither POSIX permissions nor ACLs");
            }
            Set<AclEntryFlag> flags = directory ? EnumSet.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                    : EnumSet.noneOf(AclEntryFlag.class);
            List<AclEntry> entries = new ArrayList<>(acl.getAcl());
            entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(broadPrincipal(path))
                    .setPermissions(EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA,
                            AclEntryPermission.READ_ATTRIBUTES, AclEntryPermission.READ_ACL, AclEntryPermission.SYNCHRONIZE,
                            AclEntryPermission.EXECUTE))
                    .setFlags(flags).build());
            acl.setAcl(entries);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open " + path + " to other accounts", e);
        }
    }

    /** True when another account than the owner has access beyond the owner and built-in administrative principals. */
    public static boolean reachedByOthers(Path path) {
        try {
            PosixFileAttributeView posix = findPosixView(path);
            if (posix != null) {
                return posix.readAttributes().permissions().stream().anyMatch(BroadAccess::groupOrOther);
            }
            AclFileAttributeView acl = findAclView(path);
            if (acl == null) {
                return false;
            }
            UserPrincipal owner = Files.getOwner(path);
            for (AclEntry entry : acl.getAcl()) {
                if (entry.type() == AclEntryType.ALLOW && !entry.principal().equals(owner)
                        && !ServicePrincipalAcl.isAdministrative(entry.principal())) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the protection of " + path, e);
        }
    }

    /** True when the file or folder is strictly owner-only. */
    public static boolean ownerOnly(Path path) {
        try {
            PosixFileAttributeView posix = findPosixView(path);
            if (posix != null) {
                return posix.readAttributes().permissions().stream().noneMatch(BroadAccess::groupOrOther);
            }
            AclFileAttributeView acl = findAclView(path);
            if (acl == null) {
                throw new IllegalStateException("the file system of " + path + " has neither POSIX permissions nor ACLs");
            }
            UserPrincipal owner = Files.getOwner(path);
            List<AclEntry> entries = acl.getAcl();
            return !entries.isEmpty() && entries.stream()
                    .allMatch(entry -> entry.type() == AclEntryType.ALLOW && entry.principal().equals(owner));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the protection of " + path, e);
        }
    }

    /** True when the file or folder allows only the process account, and the service account the read of a file or of a folder. */
    public static boolean ownerAndServiceRead(Path path) {
        return ownerAndRead(path, List.of(WellKnownAccount.SERVICE));
    }

    /** As {@link #ownerAndServiceRead}, for a secret of an installation: the host updater, which runs as SYSTEM, reads it too. */
    public static boolean ownerServiceAndUpdaterRead(Path path) {
        return ownerAndRead(path, List.of(WellKnownAccount.SERVICE, WellKnownAccount.SYSTEM));
    }

    private static boolean ownerAndRead(Path path, List<WellKnownAccount> readers) {
        try {
            PosixFileAttributeView posix = findPosixView(path);
            if (posix != null) {
                return posix.readAttributes().permissions().stream().noneMatch(BroadAccess::groupOrOther);
            }
            AclFileAttributeView acl = findAclView(path);
            if (acl == null) {
                throw new IllegalStateException("the file system of " + path + " has neither POSIX permissions nor ACLs");
            }
            UserPrincipal owner = ProcessAccount.principal(path.getFileSystem());
            List<UserPrincipal> reading = new ArrayList<>();
            for (WellKnownAccount reader : readers) {
                reading.add(ServicePrincipalAcl.principal(path.getFileSystem(), reader, WellKnownAccounts.host()));
            }
            boolean directory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
            List<AclEntry> entries = acl.getAcl();
            return !entries.isEmpty() && entries.stream().allMatch(entry -> entry.type() == AclEntryType.ALLOW
                    && (entry.principal().equals(owner) || reading.stream()
                            .anyMatch(reader -> ServicePrincipalAcl.isServiceRead(entry, reader, directory))));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the protection of " + path, e);
        }
    }

    /**
     * Makes a symbolic link to the target; false when the host does not let this process make links (the file system has none, or
     * the account lacks the right: Windows reports a missing privilege as a plain {@link FileSystemException}, POSIX as an
     * {@link AccessDeniedException}), so a test can skip with an assumption. Any other failure (the link is already there, its
     * folder is missing) is a mistake of the test and is thrown.
     */
    public static boolean link(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (UnsupportedOperationException noLinks) {
            return false;
        } catch (IOException failure) {
            if (failure.getClass() == FileSystemException.class || failure instanceof AccessDeniedException) {
                return false;
            }
            throw new UncheckedIOException("cannot make the link " + link, failure);
        }
    }

    private static boolean groupOrOther(PosixFilePermission permission) {
        return switch (permission) {
            case GROUP_READ, GROUP_WRITE, GROUP_EXECUTE, OTHERS_READ, OTHERS_WRITE, OTHERS_EXECUTE -> true;
            default -> false;
        };
    }

    private static UserPrincipal broadPrincipal(Path path) throws IOException {
        IOException last = null;
        WellKnownAccounts host = WellKnownAccounts.host();
        for (WellKnownAccount account : BROAD_ACCOUNTS) {
            try {
                return ServicePrincipalAcl.principal(path.getFileSystem(), account, host);
            } catch (IOException e) {
                last = e;
            }
        }
        throw new IOException("no broad principal is known to the file system", last);
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView findPosixView(Path path) {
        return Files.getFileAttributeView(path, PosixFileAttributeView.class);
    }

    @NullUnmarked
    private static @Nullable AclFileAttributeView findAclView(Path path) {
        return Files.getFileAttributeView(path, AclFileAttributeView.class);
    }
}
