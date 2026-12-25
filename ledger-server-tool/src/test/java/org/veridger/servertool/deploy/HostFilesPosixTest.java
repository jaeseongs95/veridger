// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.PosixAccess;

/**
 * What {@link HostFiles} asks {@link PosixAccess} to do with a folder of a Linux host. Giving an owner and a group to a folder is
 * the privilege of root, and a Windows host has no POSIX owner at all, so {@code PosixAccess} is played and what it is asked is
 * checked; what it does then is tested in {@code ledger-files}.
 */
@VeridgerKind("UNIT")
class HostFilesPosixTest {

    private static final UserPrincipal OWNER = () -> "veridger";
    private static final GroupPrincipal GROUP = () -> "veridger";

    private final HostFiles hostFiles = new HostFiles(new DeployFiles());

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6304")
    @Test
    @DisplayName("a folder is made with its parents and given the mode, the owner and the group by PosixAccess, as install -d -m -o -g did")
    void directoryIsMadeAndGivenItsAccess(@TempDir Path temp) throws IOException {
        Path folder = temp.resolve("etc").resolve("veridger");

        try (MockedStatic<PosixAccess> posix = mockStatic(PosixAccess.class)) {
            hostFiles.directory(folder, "rwx------", OWNER, GROUP);

            assertThat(folder).isDirectory();
            posix.verify(() -> PosixAccess.give(folder, "rwx------", OWNER, GROUP));
            posix.verifyNoMoreInteractions();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6305")
    @Test
    @DisplayName("a folder that is already there is kept and given the access again")
    void anExistingFolderIsGivenTheAccessAgain(@TempDir Path temp) throws IOException {
        Path folder = Files.createDirectory(temp.resolve("lib"));
        Files.writeString(folder.resolve("kept.jar"), "jar");

        try (MockedStatic<PosixAccess> posix = mockStatic(PosixAccess.class)) {
            hostFiles.directory(folder, "rwxr-xr-x", null, null);

            posix.verify(() -> PosixAccess.give(folder, "rwxr-xr-x", null, null));
        }
        assertThat(folder.resolve("kept.jar")).hasContent("jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6306")
    @Test
    @DisplayName("what a run is about to change is read from PosixAccess and put back through it, and nothing is read of a folder that is not there")
    void savedStateIsReadAndPutBack(@TempDir Path temp) throws IOException {
        Path folder = Files.createDirectory(temp.resolve("etc"));
        PosixAccess.State state = new PosixAccess.State(OWNER, GROUP, PosixFilePermissions.fromString("rwxr-x---"));

        try (MockedStatic<PosixAccess> posix = mockStatic(PosixAccess.class)) {
            posix.when(() -> PosixAccess.read(folder)).thenReturn(state);

            assertThat(hostFiles.save(temp.resolve("missing"))).isEmpty();
            HostFiles.Saved saved = hostFiles.save(folder).orElseThrow();
            hostFiles.restore(saved);

            assertThat(saved.path()).isEqualTo(folder);
            assertThat(saved.state()).isEqualTo(state);
            posix.verify(() -> PosixAccess.read(any()), org.mockito.Mockito.times(1));
            posix.verify(() -> PosixAccess.restore(folder, state));
        }
    }
}
