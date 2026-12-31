// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresNonPosixFileSystem;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.AclAccess;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.secret.SecretFolder;
import org.veridger.servertool.support.RecordingHostAccounts;

/**
 * PCS-034, PCS-035 (and the put-back of WSEC-10, WSEC-11): the steps of {@code prepare-host} on Windows ({@link WindowsPlatform}) and
 * what a failed run leaves behind. There is no {@code seal-host} and no hand-over of the secrets: the folders are made with the
 * access of the service account in the same step, and the secret folders with the installing user and the service account (read).
 * The platform is run on any operating system: what touches the ACLs ({@link WindowsAccess}) and the copy of the jars
 * ({@link HostFiles}) are replaced by recorders, the folders are real ones below a temporary root (a Windows path becomes a path
 * below the root, {@link WindowsPlatform#hostPath}). The real ACLs are {@code WindowsSecretsTest} and the Windows test server.
 */
@VeridgerKind("UNIT")
@ExtendWith(EnglishMessages.class)
class WindowsPlatformTest {

    private record Principal(String name) implements UserPrincipal {

        @Override
        public String getName() {
            return name;
        }
    }

    private static final UserPrincipal SYSTEM = new Principal("system");
    private static final UserPrincipal ADMINISTRATORS = new Principal("administrators");
    private static final UserPrincipal SERVICE = new Principal("service");
    private static final UserPrincipal INSTALLER = new Principal("installer");

    @TempDir
    Path tmp;

    private final WindowsAccess access = mock(WindowsAccess.class);
    private final WindowsTools tools = mock(WindowsTools.class);
    private final HostFiles host = mock(HostFiles.class);
    private final RecordingOutput output = new RecordingOutput();
    private final CliMessages messages = CliMessages.of(List.of("server-messages"));
    private final DeployLayout layout = DeployLayout.windows("veridger", "C:/ProgramData/veridger");
    private WindowsPlatform platform;
    private Path home;
    private Path secrets;
    /** The folders of the uses below the secrets (SPL-005). */
    private List<Path> folders;
    /** The folder of the attachment keys: beside the secrets, in no configuration tree (SPL-004). */
    private Path keys;

    @BeforeEach
    void setUp() throws IOException {
        RecordingHostAccounts accounts = new RecordingHostAccounts(Map.of(), Map.of(), Map.of(WellKnownAccount.SYSTEM, SYSTEM,
                WellKnownAccount.ADMINISTRATORS, ADMINISTRATORS, WellKnownAccount.SERVICE, SERVICE));
        platform = new WindowsPlatform(accounts, _ -> INSTALLER, access, tools, host, new DeployFiles(), output, messages);
        home = tmp.resolve("C/ProgramData/veridger");
        secrets = home.resolve("etc/secrets");
        folders = SecretFolder.all().stream().map(folder -> secrets.resolve(folder.directory())).toList();
        keys = home.resolve("attachment-keys");
        Files.writeString(tmp.resolve("WinSW.exe"), "winsw");
        // what a read of a path finds: a record the test can recognize
        when(access.save(any())).thenAnswer(call -> new WindowsAccess.Saved(call.getArgument(0), List.of()));
    }

    /** The host of an earlier installation: every folder, the folders of the secrets with two secrets, the folder of the keys. */
    private void installed() throws IOException {
        for (String folder : List.of("lib", "etc", "etc/drivers", "etc/driver-state", "etc/update", "logs", "data",
                "data/attachments", "attachment-keys")) {
            Files.createDirectories(home.resolve(folder));
        }
        for (Path folder : folders) {
            Files.createDirectories(folder);
        }
        Files.writeString(secrets.resolve("admin").resolve("ledger.admin.token"), "never-printed-1");
        Files.writeString(secrets.resolve("common").resolve("ledger.jdbc.password"), "never-printed-2");
    }

    private void prepare() throws IOException {
        platform.prepare(layout, tmp, tmp.resolve("jars"), tmp.resolve("driver.jar"), List.of(tmp.resolve("WinSW.exe")));
    }

    /** What an earlier release left on the folders of the uses and their secrets: the installer and the service account. */
    private void secretsAsAnEarlierReleaseLeftThem() throws IOException {
        when(access.save(argThat(path -> path != null && path.startsWith(secrets)))).thenAnswer(call -> {
            Path path = call.getArgument(0);
            return new WindowsAccess.Saved(path,
                    ServicePrincipalAcl.ownerAndService(INSTALLER, SERVICE, Files.isDirectory(path)));
        });
    }

    /** The paths that were put back, in the order they were. */
    private List<Path> restored() throws IOException {
        ArgumentCaptor<WindowsAccess.Saved> restored = ArgumentCaptor.forClass(WindowsAccess.Saved.class);
        verify(access, atLeastOnce()).restore(restored.capture());
        return restored.getAllValues().stream().map(WindowsAccess.Saved::path).toList();
    }

    private List<AclEntry> closedWith(Set<AclEntryPermission> rights) {
        return closedWith(SERVICE, rights);
    }

    private static List<AclEntry> closedWith(UserPrincipal service, Set<AclEntryPermission> rights) {
        return WindowsAccess.closedWith(SYSTEM, ADMINISTRATORS, List.of(WindowsAccess.allow(service, rights, true)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6339")
    @Test
    @DisplayName("PCS-034 a first installation: the home is closed to every account but SYSTEM and Administrators except that the service account lists it and takes nothing from the folders above, each folder is closed with the entry of the service account (jars: read and run, settings, logs, data and attachments: modify), and the secret directory, its four folders of the uses (SPL-005) and the folder of the attachment keys beside it are made with the installing user (everything) and the service account (read), nothing is read, nothing is changed in owner")
    void pcs034_aFirstInstallation() throws IOException {
        prepare();

        // the home is closed before anything stands in it, and a folder before what is made in it
        InOrder closing = inOrder(access, tools);
        // the service lists the home and nothing below it takes that from the home
        closing.verify(access).set(home, WindowsAccess.closedWith(SYSTEM, ADMINISTRATORS,
                List.of(WindowsAccess.allow(SERVICE, ServicePrincipalAcl.READ_FOLDER, false))));
        // and keeps the entries of the folders above out of it, before anything is made in it
        closing.verify(tools).keepOutInherited(home);
        verify(access).set(home.resolve("lib"), closedWith(WindowsAccess.READ_EXECUTE));
        closing.verify(access).set(home.resolve("etc"), closedWith(WindowsAccess.READ_EXECUTE));
        closing.verify(access).set(home.resolve("etc/drivers"), closedWith(WindowsAccess.READ_EXECUTE));
        verify(access).set(home.resolve("etc/driver-state"), closedWith(WindowsAccess.MODIFY));
        verify(access).set(home.resolve("etc/update"), closedWith(WindowsAccess.MODIFY));
        verify(access).set(home.resolve("logs"), closedWith(WindowsAccess.MODIFY));
        verify(access).set(home.resolve("data"), closedWith(WindowsAccess.MODIFY));
        verify(access).set(home.resolve("data/attachments"), closedWith(WindowsAccess.MODIFY));
        List<AclEntry> forSecrets = ServicePrincipalAcl.ownerAndService(INSTALLER, SERVICE, true);
        InOrder closingSecrets = inOrder(access);
        closingSecrets.verify(access).set(secrets, forSecrets);
        for (Path folder : folders) {
            closingSecrets.verify(access).set(folder, ServicePrincipalAcl.ownerAndServices(INSTALLER, List.of(SERVICE, SYSTEM), true));
        }
        verify(access).set(keys, forSecrets);
        verify(access, never()).save(any());
        verify(access, never()).restore(any());
        assertThat(forSecrets).hasSize(2);
        assertThat(folders).extracting(path -> path.getFileName().toString()).containsExactly("common", "admin", "mcp");
        assertThat(secrets).isDirectory();
        assertThat(folders).allSatisfy(folder -> assertThat(folder).isDirectory());
        assertThat(keys).isDirectory();
        assertThat(keys.startsWith(secrets)).as("the key folder is in no folder of the secrets (a configuration tree)").isFalse();
        assertThat(Files.readString(home.resolve("lib/veridger.exe"))).isEqualTo("winsw");
        assertThat(Files.readString(home.resolve("lib/veridger-admin.exe"))).isEqualTo("winsw");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6340")
    @Test
    @DisplayName("PCS-035 a re-run over an installation that has its secrets: the folders get their ACLs again, the secrets folder and the folder of the keys are not read, changed or judged, the folders of the uses and their secrets keep what they allow and additionally let the account of the host updater read, nothing fails")
    void pcs035_aRerunOnlyLetsTheUpdaterRead() throws IOException {
        installed();
        secretsAsAnEarlierReleaseLeftThem();

        prepare();

        for (String folder : List.of("", "lib", "etc", "etc/drivers", "etc/driver-state", "etc/update", "logs", "data",
                "data/attachments")) {
            verify(access).set(eq(home.resolve(folder)), any());
        }
        verify(access, never()).set(eq(secrets), any());
        verify(access, never()).set(eq(keys), any());
        verify(access, never()).save(eq(secrets));
        verify(access, never()).save(eq(keys));
        for (Path folder : folders) {
            verify(access).set(folder, ServicePrincipalAcl.ownerAndServices(INSTALLER, List.of(SERVICE, SYSTEM), true));
        }
        for (Path secret : List.of(secrets.resolve("admin").resolve("ledger.admin.token"),
                secrets.resolve("common").resolve("ledger.jdbc.password"))) {
            verify(access).set(secret, ServicePrincipalAcl.ownerAndServices(INSTALLER, List.of(SERVICE, SYSTEM), false));
        }
        verify(access, never()).restore(any());
        assertThat(Files.readString(secrets.resolve("admin").resolve("ledger.admin.token"))).isEqualTo("never-printed-1");
        assertThat(Files.readString(home.resolve("lib/veridger.exe"))).isEqualTo("winsw");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8781")
    @Test
    @DisplayName("a run over secrets that the account of the host updater can read already leaves them as they are")
    void aRunAfterThatChangesNothing() throws IOException {
        installed();
        when(access.save(argThat(path -> path != null && path.startsWith(secrets)))).thenAnswer(call -> {
            Path path = call.getArgument(0);
            return new WindowsAccess.Saved(path,
                    ServicePrincipalAcl.ownerAndServices(INSTALLER, List.of(SERVICE, SYSTEM), Files.isDirectory(path)));
        });

        prepare();

        verify(access, never()).set(argThat(path -> path != null && path.startsWith(secrets)), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8782")
    @Test
    @DisplayName("a secret that the running account may not give to the host updater is left as it is: the run goes on, takes nothing back and says which folder, what follows and what to do, without the name of a secret")
    void aSecretThatIsRefusedDoesNotStopTheRun() throws IOException {
        installed();
        secretsAsAnEarlierReleaseLeftThem();
        Path refused = secrets.resolve("admin").resolve("ledger.admin.token");
        doThrow(new AccessDeniedException(refused.toString())).when(access).set(eq(refused), any());

        prepare();

        verify(access).set(eq(secrets.resolve("admin")), any());
        verify(access).set(eq(secrets.resolve("common").resolve("ledger.jdbc.password")), any());
        verify(access, never()).restore(any());
        assertThat(output.warnings()).singleElement().asString()
                .contains(secrets.resolve("admin").toString(), "without an AOT cache", "installer")
                .doesNotContain("ledger.admin.token", "never-printed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8783")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("folders of secrets that are closed to the running account, as those of another administrator are, are left as they are with a warning each and the run goes on")
    void foldersThatAreClosedDoNotStopTheRun() throws IOException {
        installed();
        UserPrincipal other = FileSystems.getDefault().getUserPrincipalLookupService()
                .lookupPrincipalByName("NT SERVICE\\EventLog");
        Path common = secrets.resolve("common");
        Map<Path, List<AclEntry>> before = new LinkedHashMap<>();
        for (Path path : List.of(common, secrets)) {
            before.put(path, AclAccess.read(path));
        }
        try {
            for (Path path : before.keySet()) {
                AclAccess.set(path, List.of(WindowsAccess.allow(other, ServicePrincipalAcl.READ_FOLDER, false)));
            }
            when(access.save(argThat(path -> path != null && path.startsWith(common))))
                    .thenThrow(new AccessDeniedException(common.toString()));

            prepare();

            assertThat(output.warnings()).anySatisfy(warning -> assertThat(warning).contains(common.toString()));
            verify(access, never()).set(eq(common), any());
        } finally {
            for (Path path : List.of(secrets, common)) {
                AclAccess.set(path, before.get(path));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8784")
    @Test
    @DisplayName("a failure to add the read of the host updater that is no refusal of access fails the run")
    void anotherFailureStillFailsTheRun() throws IOException {
        installed();
        secretsAsAnEarlierReleaseLeftThem();
        IOException broken = new IOException("the device is not ready");
        doThrow(broken).when(access).set(eq(secrets.resolve("admin")), any());

        assertThatThrownBy(this::prepare).isSameAs(broken);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8798")
    @Test
    @DisplayName("settings that lost the mark of the installer still name the account of their installation: another account is refused")
    void settingsWithoutTheMarkStillNameTheirAccount() throws IOException {
        Path shared = home.resolve("etc/application.yaml");
        Files.createDirectories(shared.getParent());
        Files.writeString(shared, "server:\n  address: 127.0.0.1\n");

        assertThatThrownBy(() -> platform.requireSameServiceAccount(layout.withServiceAccount("virtual"), tmp,
                new MockEnvironment())).isInstanceOfSatisfying(UsageException.class,
                        refused -> assertThat(refused.code()).isEqualTo(ServerErrorCode.SERVICE_ACCOUNT_CHANGED));

        Files.writeString(shared, "ledger:\n  service:\n    account: VIRTUAL_SERVICE\n");

        assertThatThrownBy(() -> platform.requireSameServiceAccount(layout, tmp, new MockEnvironment()))
                .isInstanceOfSatisfying(UsageException.class,
                        refused -> assertThat(refused.code()).isEqualTo(ServerErrorCode.SERVICE_ACCOUNT_CHANGED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6341")
    @Test
    @DisplayName("PCS-034 / SPL-005 only the folders that are missing are made when the secrets folder exists without them (an installation made before the folders of the uses and before the attachments)")
    void pcs034_theMissingFoldersAloneAreMade() throws IOException {
        Files.createDirectories(secrets);
        Files.createDirectories(secrets.resolve("admin"));

        prepare();

        List<AclEntry> forSecrets = ServicePrincipalAcl.ownerAndService(INSTALLER, SERVICE, true);
        verify(access, never()).set(eq(secrets), any());
        List<AclEntry> forAUse = ServicePrincipalAcl.ownerAndServices(INSTALLER, List.of(SERVICE, SYSTEM), true);
        verify(access).set(secrets.resolve("common"), forAUse);
        verify(access).set(secrets.resolve("mcp"), forAUse);
        verify(access).set(keys, forSecrets);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6342")
    @Test
    @DisplayName("WSEC-10 (changed by PCS) a failure after the folders were closed (the copy of the jars) puts the ACL back of every folder that was read, the last one first; the failure of the run is the one that is reported")
    void wsec10_aLaterFailurePutsEverythingBack() throws IOException {
        installed();
        IOException full = new IOException("disk full");
        doThrow(full).when(host).copyProduct(any(), any(), any(), any());

        assertThatThrownBy(this::prepare).isSameAs(full);

        assertThat(restored()).as("the secrets and the nine folders that exist, in reverse").containsExactly(
                secrets.resolve("mcp"), secrets.resolve("admin").resolve("ledger.admin.token"), secrets.resolve("admin"),
                secrets.resolve("common").resolve("ledger.jdbc.password"), secrets.resolve("common"),
                home.resolve("data/attachments"), home.resolve("data"), home.resolve("logs"), home.resolve("etc/update"), home.resolve("etc/driver-state"),
                home.resolve("etc/drivers"), home.resolve("etc"), home.resolve("lib"), home);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6343")
    @Test
    @DisplayName("WSEC-11 (changed by PCS) a path that cannot be put back does not stop the others and is attached to the failure")
    void wsec11_aPathThatCannotBePutBackIsAttached() throws IOException {
        installed();
        IOException full = new IOException("disk full");
        doThrow(full).when(host).copyProduct(any(), any(), any(), any());
        IOException stuck = new IOException("cannot restore");
        doThrow(stuck).when(access).restore(argThat(saved -> Objects.equals(saved.path(), home.resolve("etc"))));

        assertThatThrownBy(this::prepare).isSameAs(full).hasSuppressedException(stuck);

        assertThat(restored()).as("all, although one failed").hasSize(14).endsWith(home.resolve("lib"), home);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7861")
    @Test
    @DisplayName("the folders, the secrets and the attachment keys get the entries of the given service account")
    void theFoldersAreMadeForTheGivenServiceAccount() throws IOException {
        DeployLayout given = DeployTestBeans.parameters(Map.of(DeployOptions.PLATFORM, "windows",
                DeployOptions.HOME, "C:/ProgramData/veridger", DeployOptions.JAVA, "C:/Program Files/Java/jdk-25/bin/java.exe",
                DeployOptions.JDBC_URL, "jdbc:postgresql://localhost:5432/ledger", DeployOptions.APP_ACCOUNT, "ledger_app",
                "service-account", "LocalSystem")).layout();

        platform.prepare(given, tmp, tmp.resolve("jars"), tmp.resolve("driver.jar"), List.of(tmp.resolve("WinSW.exe")));

        verify(access).set(home.resolve("lib"),
                closedWith(SYSTEM, WindowsAccess.READ_EXECUTE));
        verify(access).set(home.resolve("data"), closedWith(SYSTEM, WindowsAccess.MODIFY));
        List<AclEntry> forSecrets = ServicePrincipalAcl.ownerAndService(INSTALLER, SYSTEM, true);
        verify(access).set(secrets, forSecrets);
        verify(access).set(keys, forSecrets);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6344")
    @Test
    @DisplayName("SYS-05 pre-existing home owned by an untrusted account is refused before modifying any ACL")
    void sys05_untrustedPreExistingOwnerIsRefusedBeforeModifyingAcls() throws IOException {
        Files.createDirectories(home);
        java.nio.file.FileSystemException untrusted = new java.nio.file.FileSystemException(home.toString(), null,
                "untrusted owner");
        doThrow(untrusted).when(access).requireTrustedOwner(eq(home), any());

        assertThatThrownBy(this::prepare).isSameAs(untrusted);

        verify(access, never()).set(any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6345")
    @Test
    @DisplayName("PCS-037 WindowsAccess has no operation that changes an owner or takes a privilege: no reassign, no grantTree, no setOwner")
    void pcs037_noChangeOfOwner() {
        assertThat(Arrays.stream(WindowsAccess.class.getDeclaredMethods()).map(Method::getName).toList())
                .doesNotContain("reassign", "grantTree", "grant", "setOwner", "enable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8730")
    @Test
    @DisplayName("with a virtual account for each service, a new installation gives each secret folder to the service that reads it only")
    void aVirtualAccountForEachService() throws IOException {
        UserPrincipal mcp = new Principal("mcp");
        UserPrincipal admin = new Principal("admin");
        RecordingHostAccounts accounts = new RecordingHostAccounts(
                Map.of("NT SERVICE\\veridger", mcp, "NT SERVICE\\veridger-admin", admin), Map.of(),
                Map.of(WellKnownAccount.SYSTEM, SYSTEM, WellKnownAccount.ADMINISTRATORS, ADMINISTRATORS));
        WindowsPlatform separated = new WindowsPlatform(accounts, _ -> INSTALLER, access, tools, host, new DeployFiles(), output,
                messages);

        Map<Path, List<AclEntry>> written = new HashMap<>();
        doAnswer(call -> {
            written.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(access).set(any(), any());

        separated.prepare(layout.withServiceAccount("virtual"), tmp, tmp.resolve("jars"), tmp.resolve("driver.jar"),
                List.of(tmp.resolve("WinSW.exe")));

        assertThat(written.get(secrets)).extracting(AclEntry::principal).containsExactly(INSTALLER, mcp, admin);
        assertThat(written.get(secrets)).filteredOn(entry -> !entry.principal().equals(INSTALLER))
                .allSatisfy(entry -> assertThat(entry.flags()).isEmpty());
        assertThat(written.get(secrets.resolve("mcp"))).extracting(AclEntry::principal).containsExactly(INSTALLER, mcp, SYSTEM);
        assertThat(written.get(secrets.resolve("admin"))).extracting(AclEntry::principal).containsExactly(INSTALLER, admin, SYSTEM);
        assertThat(written.get(secrets.resolve("common"))).extracting(AclEntry::principal).containsExactly(INSTALLER, mcp, admin,
                SYSTEM);
        assertThat(written.get(keys)).extracting(AclEntry::principal).containsExactly(INSTALLER, mcp, admin);
        assertThat(written.get(home.resolve("etc/update"))).extracting(AclEntry::principal)
                .containsExactly(SYSTEM, ADMINISTRATORS, admin);
    }

}
