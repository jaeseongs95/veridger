// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/**
 * The resident program runs in the temporary folder of the system, never in the working directory of the client: a host starts
 * the client in the directory of the user's project, which can hold settings files of its own.
 */
class ResidentWorkingDirectoryTest {

    private static Path currentJavaExecutable() {
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    @Test
    @DisplayName("HEI-09 / WCL-19 the launcher starts the resident program with the temporary folder of the client environment as its working directory, not the working directory of the client")
    void theProgramRunsInTheTemporaryFolder(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path temporary = Files.createDirectories(dir.resolve("temporary"));
        Path clientJar = ResidentLauncherLifecycleTest.createStubJar(dir, WorkingDirectoryStub.class);
        ClientEnvironment environment = new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                dir.resolve("keys").toString(), currentJavaExecutable(), temporary, clientJar);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, ResidentJar.besideClient(clientJar),
                new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 2_000), processes, addressFile);
        try {
            // the stub records where it runs and ends before it is ready
            assertThatThrownBy(() -> launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS)).isInstanceOf(ResidentException.class)
                    .hasMessageStartingWith("the resident hook program ended while starting");
            Path recorded = Path.of(Files.readString(state.directory().resolve(WorkingDirectoryStub.MARKER),
                    StandardCharsets.UTF_8));
            assertThat(recorded.toRealPath()).isEqualTo(temporary.toRealPath());
            assertThat(recorded.toRealPath()).isNotEqualTo(Path.of("").toAbsolutePath().toRealPath());
        } finally {
            ResidentLauncherLifecycleTest.awaitRuntimeCleanup(home);
        }
    }

    /** A resident program that records its working directory in its state folder and ends at once (before it is ready). */
    public static final class WorkingDirectoryStub {

        static final String MARKER = "stub-working-directory";

        public static void main(String[] args) throws IOException {
            Files.writeString(Path.of(args[1]).resolve(MARKER), System.getProperty("user.dir"), StandardCharsets.UTF_8);
        }
    }
}
