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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The resident program runs in the temporary folder of the system, never in the working directory of the client: a host starts
 * the client in the directory of the user's project, which can hold settings files of its own.
 */
@VeridgerKind("CLI")
class ResidentWorkingDirectoryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1445")
    @Test
    @DisplayName("HEI-09 / WCL-19 the launcher starts the resident program with the temporary folder of the client environment as its working directory, not the working directory of the client")
    void theProgramRunsInTheTemporaryFolder(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, StubJar.create(dir, WorkingDirectoryStub.class));
        ResidentLauncher launcher = setup.launcher();
        try {
            // the stub records where it runs and ends before it is ready
            assertThatThrownBy(() -> launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS)).isInstanceOf(ResidentException.class)
                    .hasMessageStartingWith("the resident hook program ended while starting");
            Path recorded = Path.of(Files.readString(setup.state().directory().resolve(WorkingDirectoryStub.MARKER),
                    StandardCharsets.UTF_8));
            assertThat(recorded.toRealPath()).isEqualTo(setup.environment().temporary().toRealPath());
            assertThat(recorded.toRealPath()).isNotEqualTo(Path.of("").toAbsolutePath().toRealPath());
        } finally {
            ResidentLauncherLifecycleTest.awaitRuntimeCleanup(setup.home());
        }
    }

    /** A resident program that records its working directory in its state folder and ends at once (before it is ready). */
    public static final class WorkingDirectoryStub {

        static final String MARKER = "stub-working-directory";

        static void main(String[] args) throws IOException {
            Files.writeString(Path.of(args[1]).resolve(MARKER), System.getProperty("user.dir"), StandardCharsets.UTF_8);
        }
    }
}
