// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.files.AclAccess;
import org.veridger.files.InstalledServices;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServiceRole;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WindowsServiceAccount;

/**
 * {@link ServiceAccess} by the table of {@link ServiceGrants}. The file system propagates nothing by itself, so every path below
 * the home is written on its own. A folder outside the home that the settings name (another place of the attachments, of their
 * keys or of the signing keys) is the owner's: only a path there that names a service account is changed. Links are neither
 * followed nor changed. A file that an old service account owns gets the administrators as owner, because the owner of a file
 * may change its ACL whatever the ACL says. The folder of the signing keys is the one folder whose ACL a service writes itself
 * (the MCP server, at every start), so it gets the MCP server's account as owner: its rights in the folder do not let it.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public final class WindowsServiceAccess implements ServiceAccess {

    private static final String ATTACHMENTS = "ledger.attachments.directory";
    private static final String ATTACHMENT_KEYS = "ledger.attachments.key-directory";
    private static final String SIGNING_KEYS = "ledger.mcp.oauth.key-directory";
    private static final List<String> SETTINGS = List.of("application.yaml", "mcp.yaml", "local.yaml");

    private final HostAccounts accounts;
    private final WindowsTools tools;

    /** What a path had before it was changed. */
    private record Saved(Path path, UserPrincipal owner, List<AclEntry> acl, boolean keptOut) {
    }

    /** The folders with their rights, and the folder whose ACL the MCP server writes itself when the settings name one. */
    private record Grants(Map<Path, ServiceGrants.Grant> folders, @Nullable Path signingKeys) {
    }

    /** The accounts that one run works with. */
    private record Principals(Map<ServiceRole, UserPrincipal> services, Set<UserPrincipal> stale, UserPrincipal system,
            UserPrincipal administrators, UserPrincipal installer) {
    }

    @Override
    public AttachmentKeyRelocation.Reversal apply(DeployLayout layout, Function<String, Path> host, InstalledServices former)
            throws IOException {
        Path lib = host.apply(layout.lib());
        Path home = lib.getParent();
        Principals principals = principals(home.getFileSystem(), layout.services());
        Grants grants = grants(layout, host);
        for (ServiceGrants.Grant grant : grants.folders().values()) {
            // as before every elevated change of an ACL: a folder that someone else made is not taken for one of ours
            // a closed folder is passed over here as by the change below, which takes only what it can look at
            if (grant.folder().startsWith(home) && WindowsAccess.attributesIfOpen(grant.folder()).isPresent()) {
                requireTrustedOwner(grant.folder(), principals);
            }
        }
        List<Saved> saved = new ArrayList<>();
        try {
            for (ServiceGrants.Grant grant : grants.folders().values()) {
                if (Files.exists(grant.folder(), LinkOption.NOFOLLOW_LINKS)) {
                    change(grant.folder(), grant, grants, lib, principals, Set.of(), saved);
                }
            }
        } catch (IOException failure) {
            // the services are stopped and the change did not end: nothing was made that names the new accounts
            try {
                putBack(saved, principals.administrators());
            } catch (IOException notRestored) {
                // only the message is shown to the operator
                IOException both = new IOException(reason(failure) + "; " + reason(notRestored), failure);
                both.addSuppressed(notRestored);
                throw both;
            }
            throw failure;
        } catch (RuntimeException failure) {
            try {
                putBack(saved, principals.administrators());
            } catch (IOException notRestored) {
                failure.addSuppressed(notRestored);
            }
            throw failure;
        }
        return () -> restore(saved, layout, host, former, principals.administrators());
    }

    /** The folders with their rights, by folder; a folder of the table wins over the same folder named by the settings. */
    private static Grants grants(DeployLayout layout, Function<String, Path> host) throws IOException {
        Map<Path, ServiceGrants.Grant> grants = new LinkedHashMap<>();
        for (ServiceGrants.Grant grant : ServiceGrants.folders(host, layout)) {
            grants.put(grant.folder(), grant);
        }
        for (ServiceGrants.Grant grant : ServiceGrants.secrets(host, layout)) {
            grants.put(grant.folder(), grant);
        }
        Path etc = host.apply(layout.etc());
        Properties settings = HostDatabaseUpdate.readSettingsProperties(etc, SETTINGS,
                List.of(ATTACHMENTS, ATTACHMENT_KEYS, SIGNING_KEYS));
        named(grants, settings.getProperty(ATTACHMENTS), ServiceGrants.Access.MODIFY, ServiceGrants.Access.READ);
        named(grants, settings.getProperty(ATTACHMENT_KEYS), ServiceGrants.Access.SECRET, ServiceGrants.Access.SECRET);
        Path signingKeys = named(grants, settings.getProperty(SIGNING_KEYS), ServiceGrants.Access.MODIFY, null);
        for (Path selectable : HostDatabaseUpdate.selectableDirectories(etc)) {
            // the attachment screen of the admin web offers a folder only when its account can write it
            grants.putIfAbsent(selectable, ServiceGrants.both(selectable, ServiceGrants.Access.MODIFY));
        }
        return new Grants(grants, signingKeys);
    }

    private static @Nullable Path named(Map<Path, ServiceGrants.Grant> grants, @Nullable String value,
            ServiceGrants.Access mcp, ServiceGrants.@Nullable Access admin) throws IOException {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Path folder = PathGuards.userPath(value).toAbsolutePath().normalize();
            grants.putIfAbsent(folder, ServiceGrants.grant(folder, mcp, admin));
            return folder;
        } catch (InvalidPathException refused) {
            throw new IOException("Refused a folder that the settings name: " + refused.getReason(), refused);
        }
    }

    private Principals principals(FileSystem fileSystem, InstalledServices services) throws IOException {
        Map<ServiceRole, UserPrincipal> targets = accounts(accounts, fileSystem, services);
        Set<UserPrincipal> stale = new LinkedHashSet<>(targets.values());
        stale.add(accounts.wellKnown(fileSystem, WellKnownAccount.SERVICE));
        stale.add(accounts.wellKnown(fileSystem, WellKnownAccount.NETWORK_SERVICE));
        // the administrative account is never taken away, also when the services ran as it
        UserPrincipal system = accounts.wellKnown(fileSystem, WellKnownAccount.SYSTEM);
        stale.remove(system);
        InstalledServices virtual = new InstalledServices(WindowsServiceAccount.VIRTUAL_SERVICE, services.instance());
        for (ServiceRole role : ServiceRole.values()) {
            registered(fileSystem, virtual.logonName(role)).ifPresent(stale::add);
        }
        return new Principals(targets, stale, system, accounts.wellKnown(fileSystem, WellKnownAccount.ADMINISTRATORS),
                ProcessAccount.principal(fileSystem));
    }

    /** The account {@code name}; empty for the account of a service that is not registered, which no file can name. */
    private Optional<UserPrincipal> registered(FileSystem fileSystem, String name) throws IOException {
        try {
            return Optional.of(accounts.user(fileSystem, name));
        } catch (UserPrincipalNotFoundException unregistered) {
            return Optional.empty();
        }
    }

    /** The account of each service on {@code fileSystem}. */
    static Map<ServiceRole, UserPrincipal> accounts(HostAccounts accounts, FileSystem fileSystem, InstalledServices services)
            throws IOException {
        Map<ServiceRole, UserPrincipal> found = new EnumMap<>(ServiceRole.class);
        WellKnownAccount wellKnown = services.account().account();
        for (ServiceRole role : ServiceRole.values()) {
            found.put(role, wellKnown == null ? accounts.user(fileSystem, services.logonName(role))
                    : accounts.wellKnown(fileSystem, wellKnown));
        }
        return found;
    }

    /** What was made after the accounts were changed names the new ones: it is given to the former ones. */
    private void substituteNew(Set<Path> known, DeployLayout former, Function<String, Path> host) throws IOException {
        Path lib = host.apply(former.lib());
        Principals principals = principals(lib.getFileSystem(), former.services());
        Grants grants = grants(former, host);
        for (ServiceGrants.Grant grant : grants.folders().values()) {
            if (Files.exists(grant.folder(), LinkOption.NOFOLLOW_LINKS)) {
                change(grant.folder(), grant, grants, lib, principals, known, new ArrayList<>());
            }
        }
    }

    private static void requireTrustedOwner(Path folder, Principals principals) throws IOException {
        UserPrincipal owner;
        try {
            owner = AclAccess.owner(folder);
        } catch (AccessDeniedException closed) {
            // only the product closes a folder to the administrators
            return;
        }
        if (!Objects.equals(owner, principals.system()) && !Objects.equals(owner, principals.administrators())
                && !Objects.equals(owner, principals.installer()) && !principals.stale().contains(owner)) {
            throw new IOException("Refused a folder that another account owns: " + folder);
        }
    }

    /**
     * The path of a grant and what is below it, up to the folders that have a grant of their own; the paths of {@code kept} stay
     * as they are.
     */
    private void change(Path path, ServiceGrants.Grant grant, Grants grants, Path lib,
            Principals principals, Set<Path> kept, List<Saved> saved) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (PathGuards.isLinkOrReparse(attributes)) {
            return;
        }
        boolean directory = attributes.isDirectory();
        // an entry for a file with another name would reach a file that is not part of the installation
        if (!directory && hasAnotherName(path)) {
            LOG.warn("the access of {} is left as it is: the file has another name (a hard link)", path);
            return;
        }
        if (!kept.contains(path)) {
            Saved before = read(path, principals);
            saved.add(before);
            boolean ours = path.startsWith(lib.getParent()) || names(before, principals);
            List<AclEntry> changed = ours
                    ? changed(before, grant, directory, Objects.equals(path, grant.folder()), principals)
                    : before.acl();
            if (principals.stale().contains(before.owner()) && !principals.services().containsValue(before.owner())) {
                setOwner(path, principals.administrators(), principals.administrators());
            }
            if (!Objects.equals(changed, before.acl())) {
                // a folder outside the home keeps taking what the operator's folders above it give
                AclAccess.set(path, changed, path.startsWith(lib.getParent()) || before.keptOut());
            }
            if (ours && Objects.equals(path, grants.signingKeys())) {
                // after the ACL, which the administrators may change as the owner they just became
                setOwner(path, principals.services().get(ServiceRole.MCP), principals.administrators());
            }
        }
        if (directory) {
            for (Path child : kept.contains(path) ? childrenOfSaved(path, principals) : children(path)) {
                // the folders that are made in the program folder are closed to the services: the schema update's password of
                // the database owner and the updater's backups
                if (!grants.folders().containsKey(child) && !(Objects.equals(path, lib) && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))) {
                    change(child, grant, grants, lib, principals, kept, saved);
                }
            }
        }
    }

    /** Whether the file at {@code path} has another name; one that cannot be asked is taken to have none. */
    private static boolean hasAnotherName(Path path) throws IOException {
        Path name = path.getFileName();
        Path folder = path.getParent();
        if (name == null || folder == null) {
            return false;
        }
        try (PinnedDirectory pinned = PinnedDirectory.open(folder.toRealPath())) {
            pinned.isRegularFile(name.toString());
            return false;
        } catch (FileSystemException refused) {
            // also a folder or file that is closed to this account: the change takes those over as before
            return String.valueOf(refused.getReason()).startsWith("hard link");
        }
    }

    /** The owner and the ACL; a file that only its service may read is taken over first. */
    private Saved read(Path path, Principals principals) throws IOException {
        try {
            return new Saved(path, AclAccess.owner(path), AclAccess.read(path), AclAccess.keepsOutInherited(path));
        } catch (AccessDeniedException closed) {
            setOwner(path, principals.administrators(), principals.administrators());
            List<AclEntry> acl = AclAccess.read(path);
            UserPrincipal owner = acl.stream().map(AclEntry::principal).filter(principals.stale()::contains).findFirst()
                    .orElse(principals.administrators());
            return new Saved(path, owner, acl, AclAccess.keepsOutInherited(path));
        }
    }

    /** Whether a service account owns the path or has an entry there. */
    private static boolean names(Saved before, Principals principals) {
        return principals.stale().contains(before.owner())
                || before.acl().stream().anyMatch(entry -> principals.stale().contains(entry.principal()));
    }

    private static List<AclEntry> changed(Saved before, ServiceGrants.Grant grant, boolean directory, boolean granted,
            Principals principals) {
        List<AclEntry> acl = new ArrayList<>(before.acl().stream()
                .filter(entry -> !principals.stale().contains(entry.principal())).toList());
        acl.addAll(ServiceGrants.entries(grant, principals.services(), directory, granted));
        acl = new ArrayList<>(ServiceGrants.withUpdaterRead(grant, acl, principals.system(), directory));
        // whoever runs the next installation has to be able to change the ACL again
        if (acl.stream().noneMatch(entry -> entry.type() == AclEntryType.ALLOW
                && (Objects.equals(entry.principal(), principals.administrators())
                        || Objects.equals(entry.principal(), principals.installer()))
                && entry.permissions().contains(AclEntryPermission.WRITE_ACL))) {
            acl.add(WindowsAccess.allow(principals.administrators(), WindowsAccess.FULL, directory));
        }
        return List.copyOf(acl);
    }

    /**
     * The children of a folder whose access is put back afterwards. A service that was started since the change may have closed it
     * to the administrators: it is opened to them, and putting the saved access back closes it again.
     */
    private List<Path> childrenOfSaved(Path folder, Principals principals) throws IOException {
        try {
            return children(folder);
        } catch (AccessDeniedException closed) {
            setOwner(folder, principals.administrators(), principals.administrators());
            List<AclEntry> acl = new ArrayList<>(AclAccess.read(folder));
            acl.add(WindowsAccess.allow(principals.administrators(), WindowsAccess.FULL, true));
            AclAccess.set(folder, acl);
            return children(folder);
        }
    }

    private static List<Path> children(Path folder) throws IOException {
        List<Path> children = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            entries.forEach(children::add);
        }
        children.sort(null);
        return children;
    }

    /**
     * Gives what was made since the change to the former accounts and then puts every saved path back, which also closes again what
     * the first step had to open. A path that cannot be put back does not stop the others.
     */
    private void restore(List<Saved> saved, DeployLayout layout, Function<String, Path> host, InstalledServices former,
            UserPrincipal administrators) throws IOException {
        List<IOException> failures = new ArrayList<>();
        Set<Path> known = new LinkedHashSet<>();
        saved.forEach(before -> known.add(before.path()));
        try {
            substituteNew(known, layout.withServiceAccount(former.account().accountName()), host);
        } catch (IOException notRestored) {
            failures.add(notRestored);
        }
        try {
            putBack(saved, administrators);
        } catch (IOException notRestored) {
            failures.add(notRestored);
        }
        requireNone("the access of the service accounts could not be put back everywhere", failures);
    }

    /** One failure that names each of {@code failures} in its message, which is what the operator is shown. */
    private static void requireNone(String message, List<IOException> failures) throws IOException {
        if (failures.isEmpty()) {
            return;
        }
        IOException all = new IOException(message + ": "
                + failures.stream().map(WindowsServiceAccess::reason).collect(Collectors.joining("; ")));
        failures.forEach(all::addSuppressed);
        throw all;
    }

    /** The kind of the failure and its message, which for a failure of a file names the file. */
    private static String reason(Exception failure) {
        return failure.getClass().getSimpleName() + ": " + failure.getMessage();
    }

    /**
     * Makes {@code owner} the owner of {@code path}, also of a path that a service closed to the administrators, as the services
     * do with what they make for themselves. The JDK is refused there: it opens the file without backup intent, so the privilege
     * that it enables does not count. {@code takeown.exe} takes such a path for the administrators, who as its owner may open it
     * for the moment in which the JDK gives it to another account.
     */
    private void setOwner(Path path, UserPrincipal owner, UserPrincipal administrators) throws IOException {
        try {
            AclAccess.setOwner(path, owner);
        } catch (AccessDeniedException closed) {
            tools.takeOwnership(path);
            if (!Objects.equals(owner, administrators)) {
                List<AclEntry> acl = AclAccess.read(path);
                List<AclEntry> open = new ArrayList<>(acl);
                open.add(WindowsAccess.allow(administrators, WindowsAccess.FULL, false));
                AclAccess.set(path, open);
                AclAccess.setOwner(path, owner);
                AclAccess.set(path, acl);
            }
        }
    }

    /** Puts every saved path back, a path before its folder. */
    private void putBack(List<Saved> saved, UserPrincipal administrators) throws IOException {
        List<IOException> failures = new ArrayList<>();
        for (Saved before : saved.reversed()) {
            try {
                // a path that cannot be looked at is a failure, not a path that is gone
                if (PathGuards.attributesIfPresent(before.path(), LinkOption.NOFOLLOW_LINKS).isEmpty()) {
                    continue;
                }
                try {
                    AclAccess.restore(before.path(), before.acl(), before.keptOut());
                } catch (AccessDeniedException closed) {
                    // a service that ran as the new account closed it to the administrators
                    setOwner(before.path(), administrators, administrators);
                    AclAccess.restore(before.path(), before.acl(), before.keptOut());
                }
                restoreOwner(before, administrators);
            } catch (IOException notRestored) {
                failures.add(notRestored);
            }
        }
        requireNone("the saved access could not be put back everywhere", failures);
    }

    private void restoreOwner(Saved before, UserPrincipal administrators) throws IOException {
        try {
            if (!Objects.equals(AclAccess.owner(before.path()), before.owner())) {
                setOwner(before.path(), before.owner(), administrators);
            }
        } catch (AccessDeniedException closed) {
            // the restored ACL gives the administrators nothing, not even the right to read the owner
            setOwner(before.path(), before.owner(), administrators);
        }
    }
}
