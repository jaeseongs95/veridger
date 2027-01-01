// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.UsageException;
import org.veridger.files.FileKind;
import org.veridger.files.PathGuards;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.ServiceRole;
import org.veridger.files.WellKnownAccount;
import org.veridger.servertool.deploy.DeployLayout.Platform;
import org.veridger.servertool.secret.SecretFolder;

/**
 * A personal PC or a Windows server: the services are WinSW configurations ({@link WinswServices}) below one home
 * directory ({@code --home}, for example {@code C:/ProgramData/<name>}), run by the accounts that
 * {@link DeployLayout#services} names: a virtual account for each service, or one built-in account for both.
 * {@code prepare-host} (run in an elevated prompt) closes the home and its folders to every account but SYSTEM and
 * Administrators and gives the services in the same step what they need ({@link ServiceGrants}). It copies the jars, the two WinSW executables and the driver; what it
 * makes inside these folders inherits those entries. {@code mkdir}, {@code icacls} and {@code copy} did this.
 *
 * <p>The secrets are the installing user's: the secret directory with its folders of the uses ({@link SecretFolder}) and the folder of
 * the attachment keys ({@code attachment-keys} of the home, in no configuration tree) are made with the ACL
 * of {@link ServicePrincipalAcl} (the installing user with everything, the services that read the folder with read), and what
 * the store of secrets and the key setup make in them has the same entries. Why the services only read: they run with what
 * the secrets give them, and the installation does not hand the secrets over to it (the installing user stays the owner and no
 * privilege to take ownership is used). An existing folder of the secrets is never changed (a re-run by the
 * same user finds everything as it left it; the personal edition has one user). A run that fails at any step puts the ACL of the
 * folders it changed back as it found them: the services of the installation, stopped for the run, can start again.
 */
@Component
@RequiredArgsConstructor
final class WindowsPlatform implements ServicePlatform, ServiceWrappers {

    /** A drive and plain segments, with {@code /}: the form every path of a Windows installation is written in. */
    private static final String PATH = "[A-Za-z]:(?:/" + DeployForms.SEGMENT + ")+";
    /**
     * The Java runtime of Windows lives in a directory with a space and a parenthesis ({@code Program Files (x86)}); it is only
     * ever an XML element ({@link WinswServices}), where a space is as plain as a letter.
     */
    private static final String JAVA = "[A-Za-z]:(?:/(?!\\.{1,2}(?:/|$))[ " + DeployForms.NAME_CHARACTER + "]+)+";

    private final HostAccounts accounts;
    private final ProcessUser processUser;
    private final WindowsAccess access;
    private final HostFiles host;
    private final DeployFiles files;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public Platform platform() {
        return Platform.WINDOWS;
    }

    /**
     * A Windows path is written with a drive letter, {@code C:/x}; below a root the drive letter is a directory name, so it is
     * {@code <root>/C/x}.
     */
    @Override
    public Path hostPath(@Nullable Path root, String path) {
        return root == null ? files.ownPath(path)
                : root.resolve(path.replaceFirst("^([A-Za-z]):", "$1").replaceFirst("^/", ""));
    }

    @Override
    public DeployLayout layout(String name, @Nullable String home) {
        if (home == null) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        return DeployLayout.windows(name, DeployForms.requirePath(home, PATH, DeployOptions.HOME));
    }

    @Override
    public List<String> refusedOptions(DeployParameters p) {
        List<String> refused = new ArrayList<>();
        if (!DeployForms.isPath(p.java(), JAVA)) {
            refused.add(DeployOptions.JAVA);
        }
        return refused;
    }

    @Override
    public Optional<String> installedServiceAccount(DeployLayout layout, @Nullable Path root) throws IOException {
        return DeployLayout.installedWindowsAccount(hostPath(root, layout.etc()));
    }

    @Override
    public List<RenderedFile> serviceDefinitions(DeployParameters p) {
        DeployLayout layout = p.layout();
        Service mcp = Service.mcp(layout);
        Service admin = Service.admin(layout);
        return List.of(
                new RenderedFile(layout.lib() + "/" + mcp.name() + ".xml", WinswServices.configuration(p, mcp)),
                new RenderedFile(layout.lib() + "/" + admin.name() + ".xml", WinswServices.configuration(p, admin)));
    }

    @Override
    public List<Path> wrappers(CommandContext context) {
        return List.of(CliPaths.given(CliOptions.required(context, DeployOptions.WINSW), ErrorCode.INVALID_OPTION_VALUE));
    }

    @Override
    public void prepare(DeployLayout layout, @Nullable Path root, Path jars, Path driver, List<Path> wrappers) throws IOException {
        Path winsw = wrappers.getFirst();
        Path lib = hostPath(root, layout.lib());
        Path etc = hostPath(root, layout.etc());
        Path logs = hostPath(root, Objects.requireNonNull(layout.logs()));
        FileSystem fileSystem = lib.getFileSystem();
        Path home = lib.getParent();
        Path drivers = etc.resolve("drivers");
        Path driverState = hostPath(root, layout.driverStateDirectory());
        Path update = hostPath(root, layout.updateDirectory());
        Path data = hostPath(root, layout.data());
        Path attachments = hostPath(root, layout.attachmentDirectory());
        List<Path> secretFolders = secretFolders(layout, root);
        // every folder that the run protects is on a volume with ACLs, checked before an account is looked up or anything changed
        List<Path> protectedFolders = new ArrayList<>(List.of(home, lib, etc, drivers, driverState, update, logs, data, attachments));
        protectedFolders.addAll(secretFolders);
        host.requireKind(protectedFolders, FileKind.ACL);
        UserPrincipal system = accounts.wellKnown(fileSystem, WellKnownAccount.SYSTEM);
        UserPrincipal administrators = accounts.wellKnown(fileSystem, WellKnownAccount.ADMINISTRATORS);
        Map<ServiceRole, UserPrincipal> services = serviceAccounts(fileSystem, layout);
        UserPrincipal installer = processUser.current(fileSystem);
        // What each service may do in each folder ({@link ServiceGrants}); the secrets are made below. The settings folder is
        // read-only for the services so that they can never rewrite application.yaml or local.yaml; only the driver-state and
        // update subdirectories take changes.
        List<ServiceGrants.Grant> granted = ServiceGrants.folders(path -> hostPath(root, path), layout);
        // the home has its own ACL, set before any folder below it is made
        List<ServiceGrants.Grant> folders = granted.subList(1, granted.size());
        // Verify every pre-existing installation path is neither a symlink nor owned by an untrusted account before an elevated
        // run modifies ACLs or writes beneath it (prevents C:\ProgramData pre-creation squat / junction takeover).
        Set<UserPrincipal> trustedOwners = Set.of(system, administrators, installer);
        List<Path> managedPaths = new ArrayList<>(List.of(home, lib, etc, drivers, driverState, update, logs, data,
                attachments));
        for (Path path : managedPaths) {
            if (PathGuards.attributesIfPresent(path, LinkOption.NOFOLLOW_LINKS).isPresent()) {
                access.requireTrustedOwner(path, trustedOwners);
            }
        }
        for (Path secretFolder : secretFolders) {
            // a closed folder is passed over: the steps below are refused it too, and leave it as it is with a warning
            Optional<BasicFileAttributes> there = WindowsAccess.attributesIfOpen(secretFolder);
            if (there.isPresent()) {
                access.requireTrustedOwner(secretFolder, trustedOwners);
                if (!there.orElseThrow().isDirectory()) {
                    throw new FileSystemException(secretFolder.toString(), null, "not a directory");
                }
            }
        }
        // What a run changes is read first, so a failed run can put it back (nothing is changed by reading).
        List<WindowsAccess.Saved> saved = new ArrayList<>();
        for (Path path : managedPaths) {
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                saved.add(access.save(path));
            }
        }
        try {
            // the home first: a folder made below it takes what the home gives, and the file system propagates nothing by itself
            Files.createDirectories(home);
            access.set(home, WindowsAccess.closedWith(system, administrators,
                    ServiceGrants.entries(granted.getFirst(), services, true, true)));
            for (ServiceGrants.Grant folder : folders) {
                Files.createDirectories(folder.folder());
                access.set(folder.folder(), WindowsAccess.closedWith(system, administrators,
                        ServiceGrants.entries(folder, services, true, true)));
            }
            // The folders of the secrets and the folder of the attachment keys: the installing user with everything and the
            // services that read them with read, set when the folder is made. The folder above holds entries that a new folder
            // inherits, so the ACL is written at once, not left to inheritance. The host updater also reads the folders of the
            // uses; an existing one and its secrets get that read added and nothing else.
            for (ServiceGrants.Grant secrets : ServiceGrants.secrets(path -> hostPath(root, path), layout)) {
                // neither there nor missing is a folder that is closed to the running account: it is not made again
                if (Files.notExists(secrets.folder(), LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(secrets.folder());
                    List<AclEntry> acl = new ArrayList<>(ServicePrincipalAcl.ownerOnly(installer, true));
                    ServiceGrants.entries(secrets, services, true, true).stream()
                            .filter(entry -> !Objects.equals(entry.principal(), installer)).forEach(acl::add);
                    access.set(secrets.folder(), ServiceGrants.withUpdaterRead(secrets, List.copyOf(acl), system, true));
                } else {
                    keepOutInherited(secrets.folder());
                    if (secrets.updaterReads()) {
                        letTheUpdaterRead(secrets, system, saved);
                    }
                }
            }
            host.copyProduct(jars, driver, lib, drivers);
            files.copy(winsw, lib.resolve(layout.mcpName() + ".exe"));
            files.copy(winsw, lib.resolve(layout.adminName() + ".exe"));
        } catch (IOException failure) {
            putBack(saved, failure);
            throw failure;
        }
    }

    /** A folder of secrets made by another administrator may refuse this: it is left as it is with a warning. */
    private void keepOutInherited(Path folder) throws IOException {
        try {
            access.keepOutInherited(folder);
        } catch (AccessDeniedException closed) {
            output.warn(messages.get("prepare-host.not-protected", folder.toString()));
        }
    }

    /**
     * Adds the read of the host updater to an existing folder of secrets and its files, keeping what was there for a put-back.
     * The read only makes the start after an automatic update faster, so a path that the running account may not change (made
     * by another administrator) is left as it is with a warning, and the run goes on. No ownership is taken to get at it.
     */
    private void letTheUpdaterRead(ServiceGrants.Grant secrets, UserPrincipal system, List<WindowsAccess.Saved> saved)
            throws IOException {
        List<Path> paths = new ArrayList<>(List.of(secrets.folder()));
        boolean refused = false;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(secrets.folder())) {
            entries.forEach(paths::add);
        } catch (AccessDeniedException closed) {
            refused = true;
        }
        for (Path path : paths) {
            try {
                BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                boolean folder = Objects.equals(path, secrets.folder());
                if (folder || attributes.isRegularFile()) {
                    WindowsAccess.Saved before = access.save(path);
                    List<AclEntry> acl = ServiceGrants.withUpdaterRead(secrets, before.acl(), system, folder);
                    if (!Objects.equals(acl, before.acl())) {
                        access.set(path, acl);
                        saved.add(before);
                    }
                }
            } catch (AccessDeniedException closed) {
                refused = true;
            }
        }
        if (refused) {
            output.warn(messages.get("prepare-host.updater-not-let", secrets.folder().toString()));
        }
    }

    /** The account of each service; a virtual account is there only when its service is registered. */
    private Map<ServiceRole, UserPrincipal> serviceAccounts(FileSystem fileSystem, DeployLayout layout) throws IOException {
        try {
            return WindowsServiceAccess.accounts(accounts, fileSystem, layout.services());
        } catch (UserPrincipalNotFoundException unknown) {
            throw new IOException("the account " + unknown.getName() + " is not known: with virtual accounts, register both "
                    + "services before preparing the host (the installer does this)", unknown);
        }
    }

    /**
     * Puts back what was saved, the last one first (a file before its folder), and goes on when one cannot be put back: the
     * failure of the run stays the one that is reported, and what could not be put back is attached to it.
     */
    private void putBack(List<WindowsAccess.Saved> saved, IOException failure) {
        for (WindowsAccess.Saved before : saved.reversed()) {
            try {
                access.restore(before);
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
        }
    }
}
