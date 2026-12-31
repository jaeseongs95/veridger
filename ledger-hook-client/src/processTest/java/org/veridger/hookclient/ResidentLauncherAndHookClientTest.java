// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileLocks;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/**
 * Real-process and loopback-HTTP tests for {@link ResidentLauncher}, {@link HookClient}, and {@link ResidentProcess}
 * covering startup lock contention, dead/fast-exiting resident detection, and live loopback calls.
 */
@VeridgerKind("CLI")
class ResidentLauncherAndHookClientTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1426")
    @Test
    @DisplayName("HCL-LN-01 ensureRunning returns existing usable resident and handles lock contention timeout")
    void ensureRunningUsableAndLockContention(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        ResidentLauncher launcher = setup.launcher();
        ResidentAddress live = setup.ownAddress(12345);
        setup.publish(live);

        assertThat(launcher.ensureRunning(1000)).isEqualTo(live);

        // Startup lock held by another call of this JVM (through FileLocks, as every holder takes it): the start waits its 80 ms
        // for its turn and then gives up with the message that another call is starting the program
        setup.addressFile().remove();
        Path startupLock = setup.state().startupLock();
        if (!Files.exists(startupLock)) {
            Files.createFile(startupLock);
        }
        try (FileLocks.Held lock = FileLocks.lock(startupLock, java.time.Duration.ofSeconds(5))) {
            assertThat(lock.lock().isValid()).isTrue();
            assertThatThrownBy(() -> launcher.ensureRunning(80))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("another call");
        }

        // awaitGone & destroy on a dead pid return immediately without blocking
        ResidentAddress dead = new ResidentAddress(12345, 999_999_991L, 1L, "dead", ClientSetup.SECRET);
        launcher.awaitGone(dead);
        setup.processes().destroy(dead);
        assertThat(setup.processes().isLive(dead)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1427")
    @Test
    @DisplayName("HCL-LN-02 / WCL-18 ensureRunning detects fast-exiting resident process (an end that no deadline overtakes: the deadline is the one of the start command) and HookClient calls loopback /call")
    void ensureRunningFastExitAndHookClientCall(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        ResidentLauncher launcher = setup.launcher();
        Wire wire = new Wire();

        // Invalid jar causes java -jar to exit immediately with non-zero code
        assertThatThrownBy(() -> launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS))
                .isInstanceOf(ResidentException.class)
                .hasMessageContaining("ended while starting");

        try (ChildProcesses children = new ChildProcesses()) {
            Process finished = children.start(new ProcessBuilder(ClientSetup.currentJava().toString(), "-version"));
            assertThat(finished.waitFor(Waits.STUCK)).isTrue();
            ResidentLauncher.StartedResident handle = ResidentLauncher.StartedResident.ofProcess(finished);
            assertThat(handle.isAlive()).isFalse();
            assertThat(handle.exitValue()).isZero();
            handle.close();
        }

        HttpServer callServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        AtomicInteger calls = new AtomicInteger();
        callServer.createContext("/call", ex -> {
            calls.incrementAndGet();
            byte[] resp = wire.encode(new HookAnswer(0, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), new byte[0]));
            ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        callServer.start();
        try {
            HookClient hc = HookClient.of(setup.environment());
            // Nothing running -> stop() is a clean no-op
            hc.stop();
            // Nothing running -> start() starts a program: with a program file that cannot run it fails the way a call does
            assertThatThrownBy(hc::start).isInstanceOf(ResidentException.class).hasMessageContaining("ended while starting");

            setup.publish(setup.ownAddress(callServer.getAddress().getPort()));

            // A program of this build runs -> start() has nothing to do: no start, no request to it
            hc.start();
            assertThat(calls.get()).as("start asks the running program for nothing").isZero();

            HookAnswer answer = hc.call(new HookCall(List.of("pre-tool"), "{}".getBytes(StandardCharsets.UTF_8)));
            assertThat(answer.exit()).isZero();
            assertThat(answer.stdout()).isEqualTo("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            setup.addressFile().remove();
        } finally {
            callServer.stop(0);
        }
    }
}
