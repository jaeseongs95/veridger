// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.veridger.files.AclAccess;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.files.WellKnownAccounts;

/**
 * The access of an installation on a file system with ACLs (Windows), written with the ACL view of {@link AclAccess} (the
 * {@code AclFileAttributeView} of {@code ledger-files}, the one place that takes it) and no {@code icacls}:
 * <a href="https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/attribute/AclFileAttributeView.html">AclFileAttributeView</a>.
 * The rights are the ones the installer gave with {@code icacls}: the home is closed to every account but SYSTEM and
 * Administrators; the services have in each folder what {@link ServiceGrants} says. The secrets are the installing user's (a folder made by {@code prepare-host} has the ACL of
 * {@link org.veridger.files.ServicePrincipalAcl}: the installing user with everything, the service account with
 * read), and nothing is handed over to the service account (the installing user stays the owner), and no privilege is used. An ACL is written whole ({@code setAcl}) and is not
 * propagated to the children by the file system: this class sets it on each path itself, and a folder's entries are inherited
 * by what is made in it afterward.
 *
 * <p>A component, because {@link #set} changes the file system; the entries and the sets of rights are values and are built by
 * static functions ({@link #allow}, {@link #closed}, {@link #closedWith(UserPrincipal, UserPrincipal, List)} ...) that touch nothing.
 */
@Component
public final class WindowsAccess {

    static final Set<AclEntryPermission> FULL = Collections.unmodifiableSet(EnumSet.allOf(AclEntryPermission.class));
    /** icacls {@code RX}. */
    static final Set<AclEntryPermission> READ_EXECUTE = Collections.unmodifiableSet(EnumSet.of(AclEntryPermission.READ_DATA,
            AclEntryPermission.READ_NAMED_ATTRS, AclEntryPermission.EXECUTE, AclEntryPermission.READ_ATTRIBUTES,
            AclEntryPermission.READ_ACL, AclEntryPermission.SYNCHRONIZE));
    /** icacls {@code M}: everything but changing the ACL and the owner. */
    static final Set<AclEntryPermission> MODIFY;

    static {
        Set<AclEntryPermission> modify = EnumSet.allOf(AclEntryPermission.class);
        modify.remove(AclEntryPermission.WRITE_ACL);
        modify.remove(AclEntryPermission.WRITE_OWNER);
        MODIFY = Collections.unmodifiableSet(modify);
    }

    /** One ALLOW entry; a directory's entry is inherited by the files and directories created in it. */
    static AclEntry allow(UserPrincipal who, Set<AclEntryPermission> permissions, boolean directory) {
        AclEntry.Builder entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(permissions);
        if (directory) {
            entry.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
        }
        return entry.build();
    }

    /** One ALLOW entry with these inheritance flags. */
    static AclEntry inherited(UserPrincipal who, Set<AclEntryPermission> permissions, Set<AclEntryFlag> flags) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(permissions).setFlags(flags)
                .build();
    }

    /** The home: SYSTEM and Administrators with everything, nobody else. */
    static List<AclEntry> closed(UserPrincipal system, UserPrincipal administrators) {
        return List.of(allow(system, FULL, true), allow(administrators, FULL, true));
    }

    /**
     * A folder of the installation: {@link #closed} and the entries of the services ({@link ServiceGrants}), inherited by what is
     * made in the folder (the jars and the settings that the installer writes later, and what the services write).
     */
    static List<AclEntry> closedWith(UserPrincipal system, UserPrincipal administrators, List<AclEntry> services) {
        List<AclEntry> acl = new ArrayList<>(closed(system, administrators));
        acl.addAll(services);
        return List.copyOf(acl);
    }

    /**
     * A private folder of an installation or a host update: {@link #closed} and the account of this process with everything. The
     * accounts are looked up on {@code fileSystem}, so this is asked for only where the file system has ACLs.
     */
    public static List<AclEntry> closedToThisProcess(FileSystem fileSystem) throws IOException {
        return closedToThisProcess(fileSystem, true);
    }

    /** As {@link #closedToThisProcess(FileSystem)}, for a file. */
    static List<AclEntry> fileClosedToThisProcess(FileSystem fileSystem) throws IOException {
        return closedToThisProcess(fileSystem, false);
    }

    private static List<AclEntry> closedToThisProcess(FileSystem fileSystem, boolean directory) throws IOException {
        WellKnownAccounts names = WellKnownAccounts.host();
        return List.of(allow(ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.SYSTEM, names), FULL, directory),
                allow(ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.ADMINISTRATORS, names), FULL, directory),
                allow(SystemProcessUser.create().current(fileSystem), FULL, directory));
    }

    /**
     * Verifies that an existing path is neither a symbolic link or junction nor owned by an untrusted account before an elevated
     * run modifies its ACL or writes beneath it. Read-only: never changes ownership.
     */
    void requireTrustedOwner(Path path, Set<UserPrincipal> trustedOwners) throws IOException {
        PathGuards.requireNotLink(path);
        UserPrincipal owner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS);
        if (!trustedOwners.contains(owner)) {
            throw new FileSystemException(path.toString(), null, "untrusted owner");
        }
    }

    /**
     * What stands at {@code path}; empty where nothing does, and for a folder that is closed to the running account, as one of
     * another administrator is. Every other failure is thrown.
     */
    static Optional<BasicFileAttributes> attributesIfOpen(Path path) throws IOException {
        try {
            return PathGuards.attributesIfPresent(path, LinkOption.NOFOLLOW_LINKS);
        } catch (AccessDeniedException closed) {
            return Optional.empty();
        }
    }

    /** Replaces the ACL of the path. The owner is never changed. */
    void set(Path path, List<AclEntry> acl) throws IOException {
        AclAccess.set(path, acl);
    }

    /** Keeps the entries of the folders above out of a folder that the run does not write ({@link AclAccess#set} does). */
    void keepOutInherited(Path folder) throws IOException {
        PinnedDirectory.keepOutInherited(folder);
    }

    /** What a path had before a run changed it: put back by {@link #restore} when the run fails. */
    record Saved(Path path, List<AclEntry> acl) {
    }

    /** The ACL of the path, read before the first change (reading needs only the right to read the ACL). */
    Saved save(Path path) throws IOException {
        return new Saved(path, AclAccess.read(path));
    }

    /** Puts the path back as {@link #save} found it. A path whose ACL is as it was is not touched. */
    void restore(Saved saved) throws IOException {
        AclAccess.restore(saved.path(), saved.acl());
    }
}
