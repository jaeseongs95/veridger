// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/** A process is the program that wrote the address file only if its pid and its start time are the ones in the file. */
@VeridgerKind("CLI")
class ResidentProcessTest {

    private final ResidentProcess processes = new ResidentProcess();
    private final String secret = ResidentAddress.newSecret();

    private ResidentAddress address(long pid, long start) {
        return new ResidentAddress(1, pid, start, "b", secret);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1437")
    @Test
    @DisplayName("this process is live with its own start time, and not live with the start time of another moment (a reused pid) or with none")
    void aReusedPidIsNotTheProgram() {
        long pid = ProcessHandle.current().pid();
        long start = processes.startOfCurrent();
        assertThat(start).as("the platform tells the start time of the process").isPositive();

        assertThat(processes.isLive(address(pid, start))).isTrue();
        assertThat(processes.isLive(address(pid, start + 1))).as("the number is the same, the process is another").isFalse();
        assertThat(processes.isLive(address(pid, start - 60_000))).isFalse();
        assertThat(processes.isLive(address(pid, 0))).as("the program writes its start time where the platform tells it").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1438")
    @Test
    @DisplayName("a process that has ended is not live, and destroy leaves a process with another start time alone")
    void aDeadPidIsNotLiveAndAStrangerIsNotDestroyed() throws IOException, InterruptedException {
        try (ChildProcesses children = new ChildProcesses()) {
            Process child = children.start(new ProcessBuilder(java(), "-version").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD));
            ResidentAddress ofChild = address(child.pid(), child.info().startInstant().map(Instant::toEpochMilli).orElse(0L));
            assertThat(child.waitFor(Waits.STUCK)).isTrue();
            assertThat(processes.isLive(ofChild)).isFalse();
        }

        long pid = ProcessHandle.current().pid();
        processes.destroy(address(pid, processes.startOfCurrent() + 1));
        assertThat(ProcessHandle.current().isAlive()).as("this process was not destroyed").isTrue();
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1649")
    @Test
    @DisplayName("a process of another account is not the program, although its pid and its start time are the ones of the address")
    void aProcessOfAnotherAccountIsNotTheProgram() {
        Optional<String> own = ProcessAccount.name();
        long start = processes.startOfCurrent();
        assertThat(ResidentProcess.isWriter(own, start, start)).isTrue();
        assertThat(ResidentProcess.isWriter(Optional.of(own.orElse("") + "-another"), start, start)).isFalse();

        // A test cannot start a process of another account, and one may see none (hidepid on Linux; Windows without the rights of
        // an administrator names no account but one's own). Where one is visible, what the platform says of it is checked too.
        // one look at each process: a process of the machine may end at any moment, and its facts go with it
        ProcessHandle.allProcesses().filter(ProcessHandle::isAlive)
                .map(process -> Map.entry(process.pid(), process.info()))
                .filter(found -> found.getValue().user().isPresent() && !found.getValue().user().equals(own))
                .filter(found -> found.getValue().startInstant().isPresent()).findFirst()
                .ifPresent(process -> assertThat(processes.isLive(address(process.getKey(),
                        process.getValue().startInstant().orElseThrow().toEpochMilli()))).isFalse());
    }
}
