// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;

/** Recovery, retry-once, stop, and factory validation tests for {@link HookClient}. */
@VeridgerKind("CLI")
class HookClientRecoveryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1415")
    @Test
    @DisplayName("HookClient factory refuses missing resident jar and invalid home directories")
    void factoryRefusesMissingJarAndInvalidHome(@TempDir Path dir) throws IOException {
        Path clientJarOnly = Files.writeString(dir.resolve("ledger-hook-client.jar"), "client-only", StandardCharsets.UTF_8);
        ClientEnvironment environment = ClientSetup.environment(dir, clientJarOnly, ClientSetup.currentJava());

        assertThatThrownBy(() -> HookClient.of(environment))
                .isInstanceOf(NoSuchFileException.class);

        ClientEnvironment relativeHome = new ClientEnvironment("relative-home", ProcessAccount.name().orElse(""),
                environment.keyFolderText(), environment.java(), environment.temporary(), clientJarOnly);
        assertThatThrownBy(() -> HookClient.of(relativeHome))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1416")
    @Test
    @DisplayName("HookClient retries once when the initial resident refuses a call and exits, then succeeds against the replacement")
    void callRetriesOnceWhenInitialResidentExitsAndReplacementAnswers(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        Wire wire = new Wire();

        AtomicInteger replacementCalls = new AtomicInteger();
        HttpServer replacementServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        replacementServer.createContext("/call", exchange -> {
            try (exchange) {
                replacementCalls.incrementAndGet();
                wire.decodeCall(exchange.getRequestBody());
                byte[] body = wire.encode(new HookAnswer(0, "retried-ok".getBytes(StandardCharsets.UTF_8), new byte[0]));
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        replacementServer.start();

        AtomicInteger staleCalls = new AtomicInteger();
        HttpServer staleServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        try (SleepingProcess exiting = new SleepingProcess(SleepingProcess.UNTIL_ENDED)) {
            staleServer.createContext("/call", exchange -> {
                try (exchange) {
                    staleCalls.incrementAndGet();
                    setup.publish(setup.ownAddress(replacementServer.getAddress().getPort()));
                    exchange.sendResponseHeaders(401, -1);
                }
                exiting.end();
            });
            staleServer.start();
            setup.publish(exiting.address(staleServer.getAddress().getPort(), setup.jar().build()));

            HookClient hookClient = HookClient.of(setup.environment());
            HookAnswer answer = hookClient.call(new HookCall(List.of("codex"), "{}".getBytes(StandardCharsets.UTF_8)));

            assertThat(answer.exit()).isZero();
            assertThat(answer.stdout()).asString(StandardCharsets.UTF_8).isEqualTo("retried-ok");
            assertThat(staleCalls).hasValue(1);
            assertThat(replacementCalls).hasValue(1);
            exiting.assertEnded();
        } finally {
            staleServer.stop(0);
            replacementServer.stop(0);
        }
    }

    /** Stops the client whose address file names this process as a program of {@code build}: the process ends, the file is gone. */
    private static void assertStopEnds(ClientSetup setup, SleepingProcess resident, int port, String build) throws Exception {
        assertStopEnds(setup, HookClient.of(setup.environment()), resident, port, build);
    }

    private static void assertStopEnds(ClientSetup setup, HookClient client, SleepingProcess resident, int port, String build)
            throws Exception {
        setup.publish(resident.address(port, build));
        client.stop();
        resident.assertEnded();
        assertThat(setup.state().addressFile()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1417")
    @Test
    @DisplayName("HookClient stop ends both usable and other-build residents via /stop and destroys unreachable ones")
    void stopHandlesUsableOtherBuildAndUnreachableResidents(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        String thisBuild = setup.jar().build();

        // Cases 1 and 2: a program of this build and one of another build that end when they are asked to over HTTP /stop
        for (String build : List.of(thisBuild, "other-build-xyz")) {
            try (SleepingProcess resident = new SleepingProcess(SleepingProcess.UNTIL_ENDED);
                    StopServer server = new StopServer(200, resident::end)) {
                assertStopEnds(setup, resident, server.port(), build);
                assertThat(server.requests()).as(build).isEqualTo(1);
            }
        }

        // Case 3: Unreachable live resident is forcibly destroyed when /stop fails
        try (SleepingProcess unreachable = new SleepingProcess(SleepingProcess.UNTIL_ENDED)) {
            assertStopEnds(setup, unreachable, StopServer.closedPort(), thisBuild);
        }

        // Cases 4 and 5: a live resident that acknowledges /stop with HTTP 200 without exiting, and one that answers it with
        // HTTP 500, are forcibly destroyed and cleaned up. The first one is waited for before that, as long as in the product, on
        // a clock that jumps over the wait
        HookClient waiting = new HookClient(setup.jar(), setup.finder(), setup.client(),
                setup.launcher(new SkippingTicker(ResidentLauncher.GONE_WAIT_MILLIS)), HookClient.CALL_BUDGET_MILLIS, Ticker.SYSTEM);
        for (int status : new int[] {200, 500}) {
            HookClient client = status == 200 ? waiting : HookClient.of(setup.environment());
            try (SleepingProcess stubborn = new SleepingProcess(SleepingProcess.UNTIL_ENDED);
                    StopServer server = new StopServer(status, () -> { })) {
                assertStopEnds(setup, client, stubborn, server.port(), thisBuild);
                assertThat(server.requests()).as("status " + status).isEqualTo(1);
            }
        }
    }

    /** A client whose launcher sees every program as live, whatever is done to it; {@code destroyCalls} counts the forced ends. */
    private static HookClient clientOfAnUnkillableProgram(ClientSetup setup, AtomicInteger destroyCalls) {
        ResidentLauncher.ProcessControl unkillable = new ResidentLauncher.ProcessControl() {
            @Override
            public boolean isLive(ResidentAddress address) {
                return true;
            }

            @Override
            public void destroy(ResidentAddress address) {
                destroyCalls.incrementAndGet();
            }
        };
        ResidentLauncher launcher = new ResidentLauncher(setup.state(), setup.environment(), setup.jar(), setup.finder(),
                setup.client(), new ResidentEnd(unkillable, 40L, Ticker.SYSTEM), setup.addressFile(), Ticker.SYSTEM, null);
        return new HookClient(setup.jar(), setup.finder(), setup.client(), launcher, HookClient.CALL_BUDGET_MILLIS, Ticker.SYSTEM);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1418")
    @Test
    @DisplayName("HookClient stop throws ResidentException and ClientCommand exits non-zero if a live resident survives destroy")
    void stopFailsNonZeroWhenResidentSurvivesForcedDestroy(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        setup.publish(setup.ownAddress(StopServer.closedPort()));

        AtomicInteger destroyCalls = new AtomicInteger();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = new ClientCommand(clientOfAnUnkillableProgram(setup, destroyCalls),
                AgentProgram.of(setup.environment()), Wire.MAX_STDIN_BYTES, System::nanoTime).run(
                new String[] { "stop" },
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(exit).isEqualTo(2);
        assertThat(destroyCalls.get()).isGreaterThanOrEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("did not exit");
        assertThat(setup.state().addressFile()).exists();
    }
}
