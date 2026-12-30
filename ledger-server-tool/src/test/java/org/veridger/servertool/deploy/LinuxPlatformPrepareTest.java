// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.files.PosixAccess;
import org.veridger.files.WellKnownAccount;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.secret.SecretFolder;
import org.veridger.servertool.support.RecordingHostAccounts;

/**
 * What {@code prepare-host} does on a Linux server ({@link LinuxPlatform#prepare}): which folders it makes with which owner and mode,
 * in which order, what it reads first so that a failed run can put it back, and what it puts back. The file operations are those of
 * {@link HostFiles} (a test double here, because only root may give a folder to another account); the accounts are played.
 */
@VeridgerKind("UNIT")
class LinuxPlatformPrepareTest {

    private static final UserPrincipal SERVICE_USER = () -> "veridger";
    private static final GroupPrincipal SERVICE_GROUP = () -> "veridger";

    private final HostAccounts accounts = new HostAccounts() {
        @Override
        public UserPrincipal user(FileSystem fileSystem, String name) throws IOException {
            if (!"veridger".equals(name)) {
                throw new UserPrincipalNotFoundException(name);
            }
            return SERVICE_USER;
        }

        @Override
        public UserPrincipal wellKnown(FileSystem fileSystem, WellKnownAccount account) {
            throw new UnsupportedOperationException();
        }

        @Override
        public GroupPrincipal group(FileSystem fileSystem, String name) throws IOException {
            if (!"veridger".equals(name)) {
                throw new UserPrincipalNotFoundException(name);
            }
            return SERVICE_GROUP;
        }
    };

    private final HostFiles host = mock(HostFiles.class);
    private final LinuxPlatform linux = new LinuxPlatform(accounts, host, new DeployFiles());
    private final DeployLayout layout = DeployLayout.linux("veridger");

    private List<Path> changedFolders(Path root) {
        List<Path> changed = new ArrayList<>(List.of(linux.hostPath(root, layout.lib()),
                linux.hostPath(root, layout.lib()).resolve("run"), linux.hostPath(root, layout.etc()),
                linux.hostPath(root, layout.etc()).resolve("drivers"), linux.hostPath(root, layout.secretDirectory())));
        for (SecretFolder folder : SecretFolder.all()) {
            changed.add(linux.hostPath(root, layout.secretFolder(folder)));
        }
        for (String folder : List.of(layout.attachmentKeyDirectory(), layout.driverStateDirectory(), layout.updateDirectory(),
                layout.data(), layout.attachmentDirectory())) {
            changed.add(linux.hostPath(root, folder));
        }
        return changed;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6310")
    @Test
    @DisplayName("prepare makes the lib folder root's 0755, the settings folder the service group's 0750, the drivers folder 0755 and every secret, key, data and attachment folder the service user's alone 0700, then copies the jars")
    void prepareMakesTheFoldersAndCopiesTheJars(@TempDir Path root) throws IOException {
        Path jars = root.resolve("jars");
        Path driver = root.resolve("postgresql.jar");
        when(host.save(any())).thenReturn(Optional.empty());

        linux.prepare(layout, root, jars, driver, List.of());

        Path lib = linux.hostPath(root, layout.lib());
        Path etc = linux.hostPath(root, layout.etc());
        InOrder order = inOrder(host);
        order.verify(host).requireKind(org.mockito.ArgumentMatchers.argThat(paths -> paths.contains(lib) && paths.contains(etc)),
                org.mockito.ArgumentMatchers.eq(org.veridger.files.FileKind.POSIX));
        order.verify(host).directory(lib, "rwxr-xr-x", null, null);
        order.verify(host).directory(lib.resolve("run"), "rwxr-xr-x", null, null);
        order.verify(host).copyProduct(jars, driver, lib, etc.resolve("drivers"));
        // a folder is closed before what stands in it is made
        InOrder settings = inOrder(host);
        settings.verify(host).directory(etc, "rwxr-x---", null, SERVICE_GROUP);
        settings.verify(host).directory(etc.resolve("drivers"), "rwxr-xr-x", null, null);
        settings.verify(host).copyProduct(jars, driver, lib, etc.resolve("drivers"));
        for (Path folder : changedFolders(root).subList(4, changedFolders(root).size())) {
            verify(host).directory(folder, "rwx------", SERVICE_USER, SERVICE_GROUP);
        }
        verify(host, never()).restore(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7860")
    @Test
    @DisplayName("prepare gives the folders of the service to the given service account, not to the name of the instance")
    void prepareGivesTheFoldersToTheGivenServiceAccount(@TempDir Path root) throws IOException {
        UserPrincipal user = () -> "ledger-svc";
        GroupPrincipal group = () -> "ledger-svc";
        LinuxPlatform platform = new LinuxPlatform(new RecordingHostAccounts(
                Map.of("veridger", SERVICE_USER, "ledger-svc", user), Map.of("veridger", SERVICE_GROUP, "ledger-svc", group)),
                host, new DeployFiles());
        DeployLayout given = DeployTestBeans.parameters(Map.of(DeployOptions.JAVA, "/usr/bin/java", DeployOptions.JDBC_URL,
                "jdbc:postgresql://localhost:5432/ledger", DeployOptions.APP_ACCOUNT, "ledger_app",
                "service-account", "ledger-svc")).layout();
        when(host.save(any())).thenReturn(Optional.empty());

        platform.prepare(given, root, root.resolve("jars"), root.resolve("driver.jar"), List.of());

        verify(host).directory(linux.hostPath(root, layout.etc()), "rwxr-x---", null, group);
        for (Path folder : changedFolders(root).subList(4, changedFolders(root).size())) {
            verify(host).directory(folder, "rwx------", user, group);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6311")
    @Test
    @DisplayName("prepare reads what it will change first, in the order it changes it, and only what exists")
    void prepareReadsWhatItChangesFirst(@TempDir Path root) throws IOException {
        List<Path> changed = changedFolders(root);
        Path existing = changed.getFirst();
        PosixAccess.State state = new PosixAccess.State(SERVICE_USER, SERVICE_GROUP, PosixFilePermissions.fromString("rwxr-xr-x"));
        when(host.save(any())).thenReturn(Optional.empty());
        when(host.save(existing)).thenReturn(Optional.of(new HostFiles.Saved(existing, state)));

        linux.prepare(layout, root, root.resolve("jars"), root.resolve("driver.jar"), List.of());

        ArgumentCaptor<Path> saved = ArgumentCaptor.forClass(Path.class);
        verify(host, org.mockito.Mockito.times(changed.size())).save(saved.capture());
        assertThat(saved.getAllValues()).containsExactlyElementsOf(changed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6312")
    @Test
    @DisplayName("a host without the service user is refused with nothing read and nothing done")
    void anUnknownServiceUserIsRefusedBeforeAnyChange(@TempDir Path root) throws IOException {
        DeployLayout other = DeployLayout.linux("nobody-here");
        LinuxPlatform platform = new LinuxPlatform(accounts, host, new DeployFiles());
        List<Path> noWrappers = List.of();

        assertThatThrownBy(() -> platform.prepare(other, root, root, root, noWrappers))
                .isInstanceOf(UserPrincipalNotFoundException.class);

        verify(host, never()).save(any());
        verify(host, never()).directory(any(), any(), any(), any());
        verify(host, never()).copyProduct(any(), any(), any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6313")
    @Test
    @DisplayName("a file system that is not POSIX is refused by the host files before any account is looked up")
    void aFileSystemWithoutPosixPermissionsIsRefused(@TempDir Path root) throws IOException {
        doThrow(new FailureException(ServerErrorCode.HOST_UNSUPPORTED, "posix")).when(host).requireKind(any(), any());
        List<Path> noWrappers = List.of();

        assertThatThrownBy(() -> linux.prepare(layout, root, root, root, noWrappers))
                .isInstanceOfSatisfying(FailureException.class, e -> assertThat(e.code()).isEqualTo(ServerErrorCode.HOST_UNSUPPORTED));

        verify(host, never()).save(any());
        verify(host, never()).directory(any(), any(), any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6314")
    @Test
    @DisplayName("a failed run puts back what it read, the last first, goes on when one cannot be put back and reports the failure of the run with that one attached")
    void aFailedRunPutsBackWhatItChanged(@TempDir Path root) throws IOException {
        List<Path> changed = changedFolders(root);
        PosixAccess.State state = new PosixAccess.State(SERVICE_USER, SERVICE_GROUP, PosixFilePermissions.fromString("rwxr-xr-x"));
        List<HostFiles.Saved> saved = new ArrayList<>();
        for (Path path : changed) {
            HostFiles.Saved before = new HostFiles.Saved(path, state);
            saved.add(before);
            when(host.save(path)).thenReturn(Optional.of(before));
        }
        IOException failure = new IOException("disk full");
        IOException cannotRestore = new IOException("cannot put back");
        doThrow(failure).when(host).copyProduct(any(), any(), any(), any());
        doThrow(cannotRestore).when(host).restore(saved.get(2));
        Path jars = root.resolve("jars");
        Path driver = root.resolve("driver.jar");
        List<Path> noWrappers = List.of();

        assertThatThrownBy(() -> linux.prepare(layout, root, jars, driver, noWrappers))
                .isSameAs(failure).satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(cannotRestore));

        InOrder order = inOrder(host);
        for (HostFiles.Saved before : saved.reversed()) {
            order.verify(host).restore(before);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6315")
    @Test
    @DisplayName("a failure while a folder is made also puts back what was read, and stops before the jars are copied")
    void aFailureWhileMakingAFolderStopsTheRun(@TempDir Path root) throws IOException {
        Path lib = linux.hostPath(root, layout.lib());
        HostFiles.Saved before = new HostFiles.Saved(lib,
                new PosixAccess.State(SERVICE_USER, SERVICE_GROUP, PosixFilePermissions.fromString("rwxr-xr-x")));
        when(host.save(any())).thenReturn(Optional.empty());
        when(host.save(lib)).thenReturn(Optional.of(before));
        IOException failure = new IOException("read-only file system");
        doThrow(failure).when(host).directory(eq(linux.hostPath(root, layout.etc())), any(), any(), any());
        List<Path> noWrappers = List.of();

        assertThatThrownBy(() -> linux.prepare(layout, root, root, root, noWrappers)).isSameAs(failure);

        verify(host).restore(before);
        verify(host, never()).copyProduct(any(), any(), any(), any());
    }
}
