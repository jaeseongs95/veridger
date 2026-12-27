// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Another program at the port of a resident program that has ended. */
@VeridgerKind("CLI")
class AgentPipeStrangerTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1661")
    @Test
    @DisplayName("a program that has taken the port of a resident program that ended gets neither a message of the agent nor a secret; when no resident program can be started, the call of the agent is answered with that")
    void aStrangerAtThePortGetsNothing(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        AtomicInteger asked = new AtomicInteger();
        HttpServer stranger = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        stranger.createContext("/", exchange -> {
            try (exchange) {
                asked.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        stranger.start();
        try {
            // the file of a program that did not end in good order: its process is gone, and the pid is the one of another process
            ResidentAddress own = setup.ownAddress(stranger.getAddress().getPort());
            setup.publish(new ResidentAddress(own.port(), own.pid(), own.processStart() - 60_000, own.build(), own.secret()));
            ByteArrayOutputStream out = new ByteArrayOutputStream();

            int exit = new AgentPipe(SharedResident.of(setup.environment()), new PrintStream(out, true, StandardCharsets.UTF_8), System.err,
                    CallMemory.ofOneLargestCall(CallMemory.DEFAULT_WAIT), Wire.REQUESTS_AT_ONCE)
                    .run(new ByteArrayInputStream("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n"
                            .getBytes(StandardCharsets.UTF_8)));

            assertThat(exit).isZero();
            assertThat(asked).as("the requests at the port").hasValue(0);
            assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":")
                    .contains("RESIDENT_PROGRAM_UNAVAILABLE").doesNotContain(own.secret());
        } finally {
            stranger.stop(0);
        }
    }

    /** One request of the client. */
    @FunctionalInterface
    private interface Request {

        void send(ResidentClient client, ResidentAddress address) throws Exception;
    }

    private static Stream<Named<Request>> requests() {
        PrintStream nowhere = new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
        return Stream.of(
                Named.of("a hook call", (client, address) -> client.call(address, new HookCall(List.of("codex"), new byte[] {1}))),
                Named.of("a stop", ResidentClient::stop),
                Named.of("a command", (client, address) -> client.command(address,
                        new CommandRequest(List.of("mcp-check"), "folder", "en", Map.of(), Map.of(), ""), nowhere, nowhere)),
                Named.of("a message of an agent", (client, address) -> client.mcp(address, "POST", McpSession.NONE, new byte[] {1}).close()),
                Named.of("a stream of an agent", (client, address) -> client.mcp(address, "GET", McpSession.NONE, new byte[0]).close()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1681")
    @ParameterizedTest
    @MethodSource("requests")
    @DisplayName("a program that takes the port after the client has found the resident program there and before it connects gets not one byte of the request, and the client takes the request for one that was not sent")
    void aStrangerThatIsFasterGetsNothing(Request request, @TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        try (ServerSocket stranger = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<byte[]> received = pool.submit(() -> {
                try (Socket connection = stranger.accept()) {
                    // the head of a request, or nothing when the client leaves
                    return connection.getInputStream().readNBytes(1);
                }
            });
            setup.publish(setup.ownAddress(stranger.getLocalPort()));
            ResidentAddress found = setup.finder().live().orElseThrow();
            // the program ends in good order, and its port is free
            setup.addressFile().remove();

            assertThatThrownBy(() -> request.send(setup.client(), found)).isInstanceOf(ResidentUnreachableException.class);

            assertThat(received.get(60, TimeUnit.SECONDS)).isEmpty();
        }
    }
}
