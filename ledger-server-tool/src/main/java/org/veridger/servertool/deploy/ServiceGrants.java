// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.ServiceRole;
import org.veridger.servertool.secret.SecretFolder;

/**
 * What each service may do in each folder of a Windows installation: the one table that {@code prepare-host} and the change of
 * the accounts read. Where both services run as one account, that account has the wider of the two rights.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ServiceGrants {

    /** A right of a service in a folder, from the narrowest to the widest. */
    enum Access {
        /** The folder itself can be listed and passed through; nothing in it takes the right. */
        TRAVERSE,
        /** The folders can be listed and the files read. */
        READ,
        /** As {@link #READ}, with one entry that folders and files inherit: how the secrets are protected. */
        SECRET,
        /** Read and run. */
        READ_EXECUTE,
        /** Everything but changing the ACL and the owner. */
        MODIFY
    }

    /**
     * A folder of the installation and the rights of the services in it and below it.
     *
     * @param updaterReads whether the host updater, which runs as SYSTEM, is given read where the folder above gives it nothing
     */
    record Grant(Path folder, Map<ServiceRole, Access> access, boolean updaterReads) {
    }

    /** The home and the folders that are not secret. A folder below another one comes after it. */
    static List<Grant> folders(Function<String, Path> host, DeployLayout layout) {
        Path lib = host.apply(layout.lib());
        Path etc = host.apply(layout.etc());
        Path data = host.apply(layout.data());
        return List.of(
                // Java resolves the real path of a folder by listing every folder above it, so the services have to list the home
                both(lib.getParent(), Access.TRAVERSE),
                both(lib, Access.READ_EXECUTE),
                // the argument files, the extracted programs and their AOT caches: code, which a service never writes
                both(lib.resolve("run"), Access.READ_EXECUTE),
                both(etc, Access.READ_EXECUTE),
                both(etc.resolve("drivers"), Access.READ_EXECUTE),
                grant(host.apply(layout.driverStateDirectory()), Access.READ, Access.MODIFY),
                grant(host.apply(layout.updateDirectory()), null, Access.MODIFY),
                both(host.apply(Objects.requireNonNull(layout.logs())), Access.MODIFY),
                // the admin web reads attachments below the data folder, so it has to pass the folder; it writes nothing there
                grant(data, Access.MODIFY, Access.TRAVERSE),
                grant(host.apply(layout.attachmentDirectory()), Access.MODIFY, Access.READ));
    }

    /** The secret directory, its folders and the folder of the attachment keys. */
    static List<Grant> secrets(Function<String, Path> host, DeployLayout layout) {
        List<Grant> grants = new ArrayList<>();
        // the folders below are each for their own readers: with two accounts, what the directory has must not reach into them
        grants.add(both(host.apply(layout.secretDirectory()),
                layout.usesVirtualAccounts() ? Access.TRAVERSE : Access.SECRET));
        for (SecretFolder folder : SecretFolder.all()) {
            Map<ServiceRole, Access> readers = new EnumMap<>(ServiceRole.class);
            folder.readers().forEach(role -> readers.put(role, Access.SECRET));
            // the updater starts each program once with the settings it imports, to make its AOT cache
            grants.add(new Grant(host.apply(layout.secretFolder(folder)), readers, true));
        }
        grants.add(both(host.apply(layout.attachmentKeyDirectory()), Access.SECRET));
        return List.copyOf(grants);
    }

    static Grant both(Path folder, Access access) {
        return grant(folder, access, access);
    }

    static Grant grant(Path folder, @Nullable Access mcp, @Nullable Access admin) {
        Map<ServiceRole, Access> access = new EnumMap<>(ServiceRole.class);
        if (mcp != null) {
            access.put(ServiceRole.MCP, mcp);
        }
        if (admin != null) {
            access.put(ServiceRole.ADMIN, admin);
        }
        return new Grant(folder, access, false);
    }

    /**
     * The entries of the services for a path of a grant.
     *
     * @param accounts the account of each service
     * @param directory whether the path is a folder
     * @param granted whether the path is the folder of the grant itself, not one below it
     */
    static List<AclEntry> entries(Grant grant, Map<ServiceRole, UserPrincipal> accounts, boolean directory, boolean granted) {
        Map<UserPrincipal, Access> rights = new LinkedHashMap<>();
        grant.access().forEach((role, access) -> rights.merge(accounts.get(role), access,
                (one, other) -> one.compareTo(other) >= 0 ? one : other));
        List<AclEntry> entries = new ArrayList<>();
        rights.forEach((account, access) -> entries.addAll(entries(account, access, directory, granted)));
        return entries;
    }

    /**
     * {@code acl} with the read of the host updater, where the grant has it and the ACL does not give it yet. Nothing that the
     * ACL allows is changed or taken away.
     */
    static List<AclEntry> withUpdaterRead(Grant grant, List<AclEntry> acl, UserPrincipal system, boolean directory) {
        if (!grant.updaterReads()) {
            return acl;
        }
        AclEntry read = entries(system, Access.SECRET, directory, true).getFirst();
        if (acl.stream().anyMatch(entry -> entry.type() == AclEntryType.ALLOW && Objects.equals(entry.principal(), system)
                && entry.permissions().containsAll(read.permissions()) && entry.flags().containsAll(read.flags()))) {
            return acl;
        }
        List<AclEntry> more = new ArrayList<>(acl);
        more.add(read);
        return List.copyOf(more);
    }

    private static List<AclEntry> entries(UserPrincipal account, Access access, boolean directory, boolean granted) {
        return switch (access) {
            case TRAVERSE -> directory && granted
                    ? List.of(WindowsAccess.allow(account, ServicePrincipalAcl.READ_FOLDER, false))
                    : List.of();
            case READ -> directory ? readOfAFolder(account)
                    : List.of(WindowsAccess.allow(account, ServicePrincipalAcl.READ_FILE, false));
            case SECRET -> List.of(WindowsAccess.allow(account,
                    directory ? ServicePrincipalAcl.READ_FOLDER : ServicePrincipalAcl.READ_FILE, directory));
            case READ_EXECUTE -> List.of(WindowsAccess.allow(account, WindowsAccess.READ_EXECUTE, directory));
            case MODIFY -> List.of(WindowsAccess.allow(account, WindowsAccess.MODIFY, directory));
        };
    }

    /**
     * Folders and files inherit different rights: a file that inherited the right to run it would be refused by the check of the
     * private files, which allows a reader of a file no more than to read it.
     */
    private static List<AclEntry> readOfAFolder(UserPrincipal account) {
        return List.of(
                WindowsAccess.inherited(account, ServicePrincipalAcl.READ_FOLDER, Set.of(AclEntryFlag.DIRECTORY_INHERIT)),
                WindowsAccess.inherited(account, ServicePrincipalAcl.READ_FILE,
                        Set.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.INHERIT_ONLY)));
    }
}
