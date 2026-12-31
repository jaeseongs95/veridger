// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildProcesses;

/**
 * The deadline of the word {@code start} against the deadline of a host call: {@code start} (the installers and the login
 * services) waits longer than a host call may. That a host call that comes while {@code start} holds the startup lock still ends
 * with its own deadline is tested on the clock of the test ({@code HookCallTimingTest}, HTD-11). {@link LateResidentStub} is
 * a program that gets ready later than a host call may wait, the way a cold start of the real program does on a loaded PC.
 */
@VeridgerKind("CLI")
class HookClientStartDeadlineTest {

    /** How long the stub takes, after its JVM is up, until it is ready: more than a host call may wait. */
    static final long STUB_READY_AFTER_MILLIS = HookClient.START_DEADLINE_MILLIS + 1_500;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1419")
    @Test
    @DisplayName("RHS-01 the start deadline is longer than the one of a host call and well below the 120 s that the systemd user service allows its start")
    void theDeadlinesKeepTheirOrder() {
        assertThat(HookClient.START_DEADLINE_MILLIS).isEqualTo(8_000L);
        assertThat(HookClient.START_COMMAND_DEADLINE_MILLIS).isEqualTo(60_000L)
                .isGreaterThan(HookClient.START_DEADLINE_MILLIS).isLessThanOrEqualTo(120_000L / 2);
    }

    /** Ends every stub that was started for this state folder (each one names itself in a file of the folder). */
    static void endStubs(StateFolder state) throws IOException {
        if (!Files.isDirectory(state.directory())) {
            return;
        }
        try (var entries = Files.list(state.directory()); ChildProcesses stubs = new ChildProcesses()) {
            for (Path marker : entries.filter(path -> path.getFileName().toString().startsWith("stub-")).toList()) {
                stubs.track(Long.parseLong(Files.readString(marker, StandardCharsets.UTF_8).strip()));
            }
        }
    }

    /** A program that gets ready (writes its address file) {@link #STUB_READY_AFTER_MILLIS} after its JVM is up, then stays. */
    public static final class LateResidentStub {

        static void main(String[] args) throws IOException, InterruptedException {
            Path stateDir = Path.of(args[1]);
            nameStub(stateDir);
            Thread.sleep(STUB_READY_AFTER_MILLIS);
            StubJar.Program.publish(stateDir, "54323", args[2]);
            Thread.sleep(30_000L);
        }

        /** Writes the process id of this stub into the state folder, so that the test can end it ({@link HookClientStartDeadlineTest#endStubs}). */
        static void nameStub(Path stateDir) throws IOException {
            StubJar.Program.name(stateDir, "stub-" + ProcessHandle.current().pid());
        }
    }
}
