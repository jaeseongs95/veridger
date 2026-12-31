// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.RequiresNonPosixFileSystem;
import org.veridger.files.AclAccess;
import org.veridger.files.InstalledServices;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.ServiceRole;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.servertool.support.RecordingHostAccounts;
import org.veridger.testing.DirectoryLinks;

/**
 * The change of a Windows installation from one account to an account for each service ({@link WindowsServiceAccess}) on a real
 * file system with ACLs. No service is installed: the two virtual accounts are played by the virtual accounts of two services
 * that every Windows has, and the change needs no elevated prompt, because the files are the test's own.
 */
@VeridgerKind("INT")
@RequiresNonPosixFileSystem
class WindowsServiceAccessTest {

    /** The password of the database owner, which no service reads. */
    private static final String OWNER_PASSWORD = "lib/schema-update/owner-password";

    @TempDir
    Path tmp;

    private final DeployLayout single = DeployLayout.windows("veridger", "C:/ProgramData/veridger");
    private final DeployLayout separated = single.withServiceAccount("virtual");
    private final Function<String, Path> host = path -> tmp.resolve(path.replaceFirst("^([A-Za-z]):/", "$1/"));

    private static UserPrincipal principal(String name) throws IOException {
        return FileSystems.getDefault().getUserPrincipalLookupService().lookupPrincipalByName(name);
    }

    private static UserPrincipal mcp() throws IOException {
        return principal("NT SERVICE\\TrustedInstaller");
    }

    private static UserPrincipal admin() throws IOException {
        return principal("NT SERVICE\\EventLog");
    }

    private static UserPrincipal localService() throws IOException {
        return ServicePrincipalAcl.principal(FileSystems.getDefault());
    }

    /** The containers of this test: the commands of one run on the threads of its container until the test ends. */
    private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

    @AfterEach
    void closeTheContexts() {
        contexts.forEach(AnnotationConfigApplicationContext::close);
    }

    private static MockEnvironment environment() {
        return new MockEnvironment().withProperty("SystemRoot", Objects.requireNonNullElse(System.getenv("SystemRoot"), ""));
    }

    private WindowsServiceAccess access() throws IOException {
        RecordingHostAccounts accounts = new RecordingHostAccounts(
                Map.of("NT SERVICE\\veridger", mcp(), "NT SERVICE\\veridger-admin", admin()), Map.of());
        return serviceAccess(accounts, null);
    }

    /**
     * The access step as a container assembles it. The commands of the host are the product's (an elevated run takes over the
     * folders that the accounts of the services close) unless a test hands in others.
     */
    private WindowsServiceAccess serviceAccess(HostAccounts accounts, @Nullable HostCommands commands) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        contexts.add(context);
        context.setEnvironment(environment());
        context.registerBean(HostAccounts.class, () -> accounts);
        if (commands == null) {
            context.registerBean("hostCommandExecutor", SimpleAsyncTaskExecutor.class,
                    () -> new HostCommandThreads().hostCommandExecutor());
            context.register(SystemHostCommands.class);
        } else {
            context.registerBean(HostCommands.class, () -> commands);
        }
        context.register(WindowsTools.class, WindowsServiceAccess.class);
        context.refresh();
        return context.getBean(WindowsServiceAccess.class);
    }

    /** An installation whose files name LocalService, with an attachment folder outside the home. */
    private Path installed() throws IOException {
        Path home = host.apply(single.lib()).getParent();
        Path outside = tmp.resolve("outside");
        for (String folder : List.of("lib", "etc/drivers", "etc/driver-state", "etc/update", "etc/secrets/common",
                "etc/secrets/mcp", "etc/secrets/admin", "lib/run/mcp", "lib/schema-update", "logs", "data/attachments/objects", "attachment-keys")) {
            Files.createDirectories(home.resolve(folder));
        }
        Files.createDirectories(outside);
        for (String file : List.of("etc/secrets/common/ledger.jdbc.password", "etc/secrets/mcp/ledger.mcp.token",
                "etc/secrets/admin/ledger.admin.token", "data/attachments/objects/stored", "attachment-keys/key")) {
            Files.writeString(home.resolve(file), "content");
        }
        Files.writeString(outside.resolve("stored"), "content");
        Files.writeString(home.resolve(OWNER_PASSWORD), "content");
        Files.writeString(home.resolve("etc/local.yaml"),
                "ledger:\n  attachments:\n    directory: '" + outside.toString().replace('\\', '/') + "'\n");
        for (Path path : everything()) {
            if (path.startsWith(home.resolve(OWNER_PASSWORD).getParent())) {
                continue;
            }
            List<AclEntry> acl = new ArrayList<>(AclAccess.read(path));
            acl.add(WindowsAccess.allow(localService(), ServicePrincipalAcl.READ_FOLDER, Files.isDirectory(path)));
            // the operator's folder outside the home takes what the folders above it give, as a folder that is made there does
            AclAccess.set(path, acl, path.startsWith(home));
        }
        return home;
    }

    private List<Path> everything() throws IOException {
        try (Stream<Path> paths = Stream.concat(Files.walk(host.apply(single.lib()).getParent()),
                Files.walk(tmp.resolve("outside")))) {
            return paths.toList();
        }
    }

    /** The names that the change looks up, with the account of the test as the former account of the services. */
    private WindowsServiceAccess accessFromTheTestAccount() throws IOException {
        return accessFromTheTestAccount(null);
    }

    private WindowsServiceAccess accessFromTheTestAccount(@Nullable HostCommands commands) throws IOException {
        UserPrincipal self = Files.getOwner(tmp);
        return serviceAccess(new RecordingHostAccounts(
                Map.of("NT SERVICE\\veridger", mcp(), "NT SERVICE\\veridger-admin", admin()), Map.of(),
                Map.of(WellKnownAccount.SERVICE, self, WellKnownAccount.ADMINISTRATORS, self)), commands);
    }

    /**
     * A folder made after {@link #installed()}: it takes only what its parent hands down, so the test writes its ACL to keep its
     * own access, as its owner may.
     */
    private Path added(Path folder, AclEntry other) throws IOException {
        Files.createDirectories(folder);
        AclAccess.set(folder, List.of(WindowsAccess.allow(Files.getOwner(folder), WindowsAccess.FULL, true), other));
        return folder;
    }

    private Map<Path, List<AclEntry>> acls() throws IOException {
        Map<Path, List<AclEntry>> acls = new LinkedHashMap<>();
        for (Path path : everything()) {
            acls.put(path, AclAccess.read(path));
        }
        return acls;
    }

    /** What the ACL of the path allows the account. */
    private static Set<AclEntryPermission> rights(Path path, UserPrincipal account) throws IOException {
        return AclAccess.read(path).stream()
                .filter(entry -> entry.type() == AclEntryType.ALLOW && entry.principal().equals(account))
                .flatMap(entry -> entry.permissions().stream()).collect(Collectors.toSet());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10695")
    @Test
    @DisplayName("the change to an account for each service takes LocalService off every file and gives each service its own secrets only")
    void theFilesAreGivenToTheAccountOfEachService() throws IOException {
        Path home = installed();

        access().apply(separated, host, InstalledServices.localService());

        for (Path path : everything()) {
            assertThat(rights(path, localService())).as("LocalService on %s", path).isEmpty();
        }
        assertThat(rights(home.resolve(OWNER_PASSWORD), mcp())).isEmpty();
        assertThat(rights(home.resolve(OWNER_PASSWORD), admin())).isEmpty();
        // the programs that the services start are read by both and written by neither
        for (UserPrincipal service : List.of(mcp(), admin())) {
            assertThat(rights(home.resolve("lib/run/mcp"), service)).contains(AclEntryPermission.READ_DATA)
                    .doesNotContain(AclEntryPermission.WRITE_DATA, AclEntryPermission.DELETE);
        }
        Path secrets = home.resolve("etc/secrets");
        assertThat(rights(secrets.resolve("mcp/ledger.mcp.token"), mcp())).isEqualTo(ServicePrincipalAcl.READ_FILE);
        assertThat(rights(secrets.resolve("mcp/ledger.mcp.token"), admin())).isEmpty();
        assertThat(rights(secrets.resolve("admin/ledger.admin.token"), admin())).isEqualTo(ServicePrincipalAcl.READ_FILE);
        assertThat(rights(secrets.resolve("admin/ledger.admin.token"), mcp())).isEmpty();
        assertThat(rights(secrets.resolve("common/ledger.jdbc.password"), mcp())).isEqualTo(ServicePrincipalAcl.READ_FILE);
        assertThat(rights(secrets.resolve("common/ledger.jdbc.password"), admin())).isEqualTo(ServicePrincipalAcl.READ_FILE);
        assertThat(rights(home.resolve("attachment-keys/key"), admin())).isEqualTo(ServicePrincipalAcl.READ_FILE);
        for (Path stored : List.of(home.resolve("data/attachments/objects/stored"), tmp.resolve("outside/stored"))) {
            assertThat(rights(stored, mcp())).as("%s", stored).isEqualTo(WindowsAccess.MODIFY);
            assertThat(rights(stored, admin())).as("%s", stored).isEqualTo(ServicePrincipalAcl.READ_FILE);
        }
        assertThat(rights(home.resolve("etc/driver-state"), mcp())).isEqualTo(ServicePrincipalAcl.READ_FOLDER);
        assertThat(rights(home.resolve("etc/driver-state"), admin())).isEqualTo(WindowsAccess.MODIFY);
        assertThat(rights(home.resolve("etc/update"), mcp())).isEmpty();
        assertThat(rights(home.resolve("data"), admin())).isEqualTo(ServicePrincipalAcl.READ_FOLDER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10735")
    @Test
    @DisplayName("a folder that can be selected for the attachments can be written by both services")
    void aSelectableFolderCanBeWrittenByBothServices() throws IOException {
        Path home = installed();
        Path selectable = added(tmp.resolve("outside/selectable"),
                WindowsAccess.allow(localService(), WindowsAccess.MODIFY, true));
        Files.writeString(home.resolve("etc/local.yaml"),
                "    allowed-directories:\n      - '" + selectable.toString().replace('\\', '/') + "'\n",
                StandardOpenOption.APPEND);

        access().apply(separated, host, InstalledServices.localService());

        assertThat(rights(selectable, mcp())).isEqualTo(WindowsAccess.MODIFY);
        assertThat(rights(selectable, admin())).isEqualTo(WindowsAccess.MODIFY);
    }

    /**
     * Only an administrator may give a folder to another account: in an elevated run the folder is checked to be the MCP
     * server's, in any other run the refusal of that very change is what shows that it was asked for.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10736")
    @Test
    @DisplayName("the folder of the signing keys, whose ACL the MCP server writes, is given to the account of the MCP server")
    void theSigningKeyFolderIsGivenToTheMcpServer() throws IOException {
        Path home = installed();
        Path keys = added(home.resolve("oauth-keys"), WindowsAccess.allow(localService(), WindowsAccess.MODIFY, true));
        Files.writeString(home.resolve("etc/local.yaml"),
                "  mcp:\n    oauth:\n      key-directory: '" + keys.toString().replace('\\', '/') + "'\n",
                StandardOpenOption.APPEND);
        UserPrincipal former = Files.getOwner(keys);
        Map<Path, List<AclEntry>> before = acls();
        AttachmentKeyRelocation.Reversal change;
        try {
            change = accessFromTheTestAccount().apply(separated, host, InstalledServices.localService());
        } catch (FileSystemException refused) {
            assertThat(refused.getFile()).isEqualTo(keys.toString());
            assertThat(acls()).isEqualTo(before);
            assertThat(Files.getOwner(keys)).isEqualTo(former);
            return;
        }
        assertThat(Files.getOwner(keys)).isEqualTo(mcp());
        assertThat(Files.getOwner(home.resolve("logs"))).isNotEqualTo(mcp());
        // as the MCP server does at its start. It owns the folder by then; this account does not and could not mark the ACL
        // after closing itself out, so it writes the entries alone
        Files.getFileAttributeView(keys, AclFileAttributeView.class)
                .setAcl(List.of(WindowsAccess.allow(mcp(), WindowsAccess.FULL, true)));

        change.run();

        assertThat(Files.getOwner(keys)).isEqualTo(former);
        assertThat(AclAccess.read(keys)).isEqualTo(before.get(keys));
    }

    private static UserPrincipal system() throws IOException {
        return ServicePrincipalAcl.principal(FileSystems.getDefault(), WellKnownAccount.SYSTEM, WellKnownAccounts.host());
    }

    /** As an installation of an earlier release: the account of the host updater has nothing on the secrets and the keys. */
    private void withoutTheUpdater(Path home) throws IOException {
        List<Path> closed = new ArrayList<>();
        for (String folder : List.of("etc/secrets", "attachment-keys")) {
            try (Stream<Path> paths = Files.walk(home.resolve(folder))) {
                paths.forEach(closed::add);
            }
        }
        for (Path path : closed) {
            AclAccess.set(path, AclAccess.read(path).stream().filter(entry -> !entry.principal().equals(uncheckedSystem())).toList());
        }
    }

    private static UserPrincipal uncheckedSystem() {
        try {
            return system();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10739")
    @Test
    @DisplayName("the change of the accounts lets the account of the host updater read the secrets that the services import, "
            + "and nothing else of them; taking it back restores what was there")
    void theUpdaterMayReadWhatTheServicesImport() throws IOException {
        Path home = installed();
        withoutTheUpdater(home);
        Map<Path, List<AclEntry>> before = acls();
        Path secrets = home.resolve("etc/secrets");

        AttachmentKeyRelocation.Reversal change = access().apply(separated, host, InstalledServices.localService());

        for (String folder : List.of("common", "mcp", "admin")) {
            assertThat(rights(secrets.resolve(folder), system())).as(folder).isEqualTo(ServicePrincipalAcl.READ_FOLDER);
        }
        for (String file : List.of("common/ledger.jdbc.password", "mcp/ledger.mcp.token", "admin/ledger.admin.token")) {
            assertThat(rights(secrets.resolve(file), system())).as(file).isEqualTo(ServicePrincipalAcl.READ_FILE);
        }
        for (Path untouched : List.of(secrets, home.resolve("attachment-keys"), home.resolve("attachment-keys/key"))) {
            assertThat(rights(untouched, system())).as("%s", untouched).isEmpty();
        }
        Path made = Files.writeString(secrets.resolve("mcp/made-in-between"), "content");

        change.run();

        Map<Path, List<AclEntry>> after = acls();
        after.remove(made);
        assertThat(after).isEqualTo(before);
        assertThat(rights(made, system())).contains(AclEntryPermission.READ_DATA)
                .doesNotContain(AclEntryPermission.WRITE_DATA, AclEntryPermission.DELETE, AclEntryPermission.WRITE_ACL);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10696")
    @Test
    @DisplayName("taking the change back restores every ACL and gives a file made in between to the former account")
    void takingTheChangeBackRestoresEveryAcl() throws IOException {
        Path home = installed();
        Map<Path, List<AclEntry>> before = acls();
        AttachmentKeyRelocation.Reversal change = access().apply(separated, host, InstalledServices.localService());
        Path made = Files.writeString(home.resolve("etc/secrets/mcp/made-in-between"), "content");

        change.run();

        Map<Path, List<AclEntry>> after = acls();
        after.remove(made);
        assertThat(after).isEqualTo(before);
        assertThat(rights(made, localService())).isNotEmpty();
        assertThat(rights(made, mcp())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWS210")
    @Test
    @DisplayName("a folder outside the home goes on taking what the folders above give, after the change and after it is "
            + "taken back")
    void aFolderOutsideTheHomeKeepsItsInheritance() throws IOException {
        installed();
        Path outside = tmp.resolve("outside");
        assertThat(AclAccess.keepsOutInherited(outside)).isFalse();

        AttachmentKeyRelocation.Reversal change = access().apply(separated, host, InstalledServices.localService());
        assertThat(AclAccess.keepsOutInherited(outside)).isFalse();

        change.run();
        assertThat(AclAccess.keepsOutInherited(outside)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWS211")
    @Test
    @DisplayName("a file that has another name keeps its access: the account change adds no entry to it")
    void aFileWithAnotherNameKeepsItsAccess() throws IOException {
        Path home = installed();
        Path elsewhere = Files.writeString(tmp.resolve("elsewhere"), "content");
        Files.createLink(home.resolve("logs/second-name"), elsewhere);
        List<AclEntry> before = AclAccess.read(elsewhere);

        access().apply(separated, host, InstalledServices.localService());

        assertThat(AclAccess.read(elsewhere)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10746")
    @Test
    @DisplayName("taking the change back succeeds where a folder is closed to the administrators, which a service does with "
            + "its own folders, and leaves it closed as before")
    void aFolderThatIsClosedToTheAdministratorsIsPutBack() throws IOException, InterruptedException {
        Path home = installed();
        Path closed = home.resolve("data/attachments/objects");
        Path stored = closed.resolve("stored");
        AclAccess.set(closed, List.of(WindowsAccess.allow(mcp(), WindowsAccess.FULL, true)));
        List<AclEntry> before = AclAccess.read(closed);
        List<AclEntry> beforeStored = AclAccess.read(stored);
        try {
            UserPrincipal self = Files.getOwner(tmp);
            HostCommands takeown = mock(HostCommands.class);
            // what taking the ownership gives the administrators, whom the test account plays: the right to set an owner
            when(takeown.run(any())).thenAnswer(_ -> {
                List<AclEntry> opened = new ArrayList<>(AclAccess.read(closed));
                opened.add(WindowsAccess.allow(self, Set.of(AclEntryPermission.WRITE_OWNER), true));
                AclAccess.set(closed, opened);
                return new CommandResult(0, "", "", false);
            });
            AttachmentKeyRelocation.Reversal change = accessFromTheTestAccount(takeown).apply(separated, host,
                    InstalledServices.localService());

            change.run();

            ArgumentCaptor<CommandSpec> taken = ArgumentCaptor.forClass(CommandSpec.class);
            verify(takeown, atLeastOnce()).run(taken.capture());
            assertThat(taken.getValue().arguments()).endsWith("/f", closed.toString(), "/a")
                    .first().asString().endsWith("takeown.exe");
            assertThat(AclAccess.read(closed)).isEqualTo(before);
            assertThat(AclAccess.read(stored)).isEqualTo(beforeStored);
        } finally {
            // so that the folder of the test can be removed
            AclAccess.set(closed, List.of(WindowsAccess.allow(Files.getOwner(tmp), WindowsAccess.FULL, true)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10747")
    @Test
    @DisplayName("a path that cannot be put back is named in the failure, and the other paths are put back")
    void theFailureNamesThePathThatCannotBePutBack() throws IOException {
        Path home = installed();
        Path replaced = home.resolve("logs");
        Path etc = home.resolve("etc");
        List<AclEntry> before = AclAccess.read(etc);
        AttachmentKeyRelocation.Reversal change = access().apply(separated, host, InstalledServices.localService());
        Files.delete(replaced);
        DirectoryLinks.createDirectoryLink(replaced, tmp.resolve("outside"));

        assertThatThrownBy(change::run).isInstanceOf(IOException.class).hasMessageContaining(replaced.toString());

        assertThat(AclAccess.read(etc)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10748")
    @Test
    @DisplayName("what the services get on the home lets them resolve the real path of a folder below it, as they do at their start")
    void theFoldersBelowTheHomeCanBeResolved() throws IOException {
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path data = Files.createDirectories(home.resolve("data"));
        UserPrincipal self = Files.getOwner(tmp);
        ServiceGrants.Grant ofTheHome = ServiceGrants.folders(host, separated).getFirst();
        List<AclEntry> before = AclAccess.read(home);
        // nothing on the home but what the table gives the services, which this account plays
        AclAccess.set(home, ServiceGrants.entries(ofTheHome, Map.of(ServiceRole.MCP, self, ServiceRole.ADMIN, self), true, true));
        try {
            assertThat(data.toRealPath()).exists();
        } finally {
            AclAccess.set(home, before);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10697")
    @Test
    @DisplayName("a change that stops at a folder it cannot list puts back what it had changed")
    void aChangeThatStopsHalfwayIsTakenBack() throws IOException {
        Path home = installed();
        Path closed = home.resolve("logs");
        List<AclEntry> acl = new ArrayList<>(AclAccess.read(closed));
        acl.addFirst(AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(Files.getOwner(tmp))
                .setPermissions(AclEntryPermission.READ_DATA).build());
        AclAccess.set(closed, acl);
        Map<Path, List<AclEntry>> before;
        try {
            before = new LinkedHashMap<>();
            for (Path path : List.of(home, home.resolve("lib"), home.resolve("etc"), home.resolve("etc/driver-state"), closed)) {
                before.put(path, AclAccess.read(path));
            }

            assertThatThrownBy(() -> access().apply(separated, host, InstalledServices.localService()))
                    .isInstanceOf(AccessDeniedException.class);

            for (Map.Entry<Path, List<AclEntry>> path : before.entrySet()) {
                assertThat(AclAccess.read(path.getKey())).as("%s", path.getKey()).isEqualTo(path.getValue());
            }
        } finally {
            AclAccess.set(closed, acl.subList(1, acl.size()));
        }
    }
}
