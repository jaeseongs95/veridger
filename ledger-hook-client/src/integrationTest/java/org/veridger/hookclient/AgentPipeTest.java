// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What an agent that has started the MCP command reads and what the resident program gets, with a loopback server as the program. */
@VeridgerKind("INT")
class AgentPipeTest {

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":{}}";
    private static final String INITIALIZED = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private static final String BEGUN = "{\"jsonrpc\":\"2.0\",\"id\":0,\"result\":{\"protocolVersion\":\"2025-11-25\"}}";
    private static final String CALL = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"id\":1,\"text\":\"한글\"}}";
    private static final String RESULT = "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{}}";
    /** Only bounds a test that hangs. */
    private static final long HANGS_SECONDS = 30;

    /** One request as the program got it. */
    private record Received(String method, @Nullable String session, @Nullable String protocol, @Nullable String authorization, String body) {
    }

    /** What the program does with a message that is no beginning of a session. */
    @FunctionalInterface
    private interface Behaviour {
        void answer(HttpExchange exchange, Received request) throws IOException;
    }

    private final ClientSetup setup;
    private final HttpServer program = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    private final ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private Behaviour calls = (exchange, _) -> send(exchange, 200, "application/json", RESULT);
    private Behaviour streams = (exchange, _) -> exchange.sendResponseHeaders(405, -1);
    private int sessions;

    AgentPipeTest(@TempDir Path dir) throws IOException {
        setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        program.setExecutor(handlers);
        program.createContext(ResidentClient.MCP_PATH, this::handle);
        program.start();
        setup.publish(setup.ownAddress(program.getAddress().getPort()));
    }

    @AfterEach
    void end() {
        program.stop(0);
        handlers.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Received request = new Received(exchange.getRequestMethod(), exchange.getRequestHeaders().getFirst("Mcp-Session-Id"),
                    exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"), exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            received.add(request);
            if (Objects.equals(INITIALIZE, request.body())) {
                exchange.getResponseHeaders().set("Mcp-Session-Id", "session-" + ++sessions);
                send(exchange, 200, "application/json", BEGUN);
            } else if (Objects.equals("GET", request.method())) {
                streams.answer(exchange, request);
            } else if (Objects.equals("DELETE", request.method()) || !request.body().contains("\"id\"")) {
                exchange.sendResponseHeaders(202, -1);
            } else {
                calls.answer(exchange, request);
            }
        }
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** What the agent reads when it sends these lines and closes the input. */
    private List<String> answersTo(String... lines) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = pipe(out).run(new ByteArrayInputStream((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8)));
        assertThat(exit).isZero();
        return out.toString(StandardCharsets.UTF_8).lines().toList();
    }

    private AgentPipe pipe(ByteArrayOutputStream out) throws IOException {
        return new AgentPipe(SharedResident.of(setup.environment()), new PrintStream(out, true, StandardCharsets.UTF_8), System.err);
    }

    private List<Received> calls() {
        return received.stream().filter(request -> request.body().contains("tools/")).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10269")
    @Test
    @DisplayName("a message reaches the program as the agent wrote it, with the secret of the address file, and after the beginning with the session and the version that the server gave; the answers are lines, and the session ends with the agent")
    void theMessagesAndTheAnswersAreHandedOn() throws Exception {
        List<String> answers = answersTo(INITIALIZE, INITIALIZED, CALL);

        assertThat(answers).containsExactly(BEGUN, RESULT);
        assertThat(received.getFirst()).satisfies(first -> {
            assertThat(first.body()).isEqualTo(INITIALIZE);
            assertThat(first.session()).isNull();
            assertThat(first.protocol()).isNull();
            assertThat(first.authorization()).startsWith("Basic ");
        });
        assertThat(received.get(1).body()).as("before any call").isEqualTo(INITIALIZED);
        assertThat(calls()).singleElement().satisfies(call -> {
            assertThat(call.body()).isEqualTo(CALL);
            assertThat(call.session()).isEqualTo("session-1");
            assertThat(call.protocol()).isEqualTo("2025-11-25");
        });
        assertThat(received.getLast()).extracting(Received::method, Received::session).containsExactly("DELETE", "session-1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10270")
    @Test
    @DisplayName("an answer that is a stream comes as one line for each message of it, also one whose text has several lines")
    void aStreamIsLines() throws Exception {
        String progress = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}";
        calls = (exchange, _) -> send(exchange, 200, "text/event-stream;charset=UTF-8", ": a comment\n\nevent: message\ndata: " + progress
                + "\n\nid: 1\ndata: {\"jsonrpc\":\"2.0\",\"id\":7,\ndata: \"result\":{}}\n\n");

        assertThat(answersTo(INITIALIZE, INITIALIZED, CALL)).hasSize(3).contains(progress, "{\"jsonrpc\":\"2.0\",\"id\":7,  \"result\":{}}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10271")
    @Test
    @DisplayName("a call that takes long does not hold up the next one")
    void aLongCallHoldsUpNothing() throws Exception {
        CountDownLatch nextAnswered = new CountDownLatch(1);
        String next = CALL.replace("7", "8");
        calls = (exchange, request) -> {
            if (Objects.equals(CALL, request.body())) {
                await(nextAnswered);
                send(exchange, 200, "application/json", RESULT);
            } else {
                send(exchange, 200, "application/json", RESULT.replace("7", "8"));
                nextAnswered.countDown();
            }
        };

        assertThat(answersTo(INITIALIZE, INITIALIZED, CALL, next)).containsExactlyInAnyOrder(BEGUN, RESULT, RESULT.replace("7", "8"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10272")
    @Test
    @DisplayName("a session that the server does not know any more is begun again and the call sent once more, and the agent sees its answer only")
    void aLostSessionIsBegunAgain() throws Exception {
        calls = (exchange, request) -> {
            if (Objects.equals("session-1", request.session())) {
                send(exchange, 404, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{}}");
            } else {
                send(exchange, 200, "application/json", RESULT);
            }
        };

        assertThat(answersTo(INITIALIZE, INITIALIZED, CALL)).containsExactly(BEGUN, RESULT);

        assertThat(calls()).extracting(Received::session).containsExactly("session-1", "session-2");
        assertThat(received).filteredOn(request -> Objects.equals(INITIALIZED, request.body())).extracting(Received::session)
                .containsExactly("session-1", "session-2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10273")
    @Test
    @DisplayName("a message that the server sends of its own accord reaches the agent while the agent waits")
    void theMessagesOfTheServerArrive() throws Exception {
        String changed = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}";
        CountDownLatch arrived = new CountDownLatch(1);
        streams = (exchange, _) -> send(exchange, 200, "text/event-stream", "data: " + changed + "\n\n");
        // the call is answered when the agent has read the message
        calls = (exchange, _) -> {
            await(arrived);
            send(exchange, 200, "application/json", RESULT);
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream() {
            @Override
            public synchronized void write(byte[] bytes, int from, int length) {
                super.write(bytes, from, length);
                if (new String(bytes, from, length, StandardCharsets.UTF_8).contains("list_changed")) {
                    arrived.countDown();
                }
            }
        };

        pipe(out).run(new ByteArrayInputStream((INITIALIZE + "\n" + INITIALIZED + "\n" + CALL + "\n").getBytes(StandardCharsets.UTF_8)));

        assertThat(out.toString(StandardCharsets.UTF_8).lines()).containsExactly(BEGUN, changed, RESULT);
    }

    static Stream<Arguments> failures() {
        return Stream.of(
                Arguments.argumentSet("a refusal of the server", (Behaviour) (exchange, _) -> send(exchange, 400, "application/json",
                        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"No\"}}"),
                        "{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-32600,\"message\":\"No\"}}"),
                Arguments.argumentSet("a status without a word", (Behaviour) (exchange, _) -> exchange.sendResponseHeaders(503, -1),
                        "with the status 503"),
                Arguments.argumentSet("an answer without a result", (Behaviour) (exchange, _) -> send(exchange, 200, "text/event-stream", ""),
                        "SERVER_ANSWER_LOST: "),
                Arguments.argumentSet("a connection that breaks off", (Behaviour) (exchange, _) -> {
                    exchange.sendResponseHeaders(200, 100);
                    exchange.getResponseBody().write('{');
                }, "SERVER_ANSWER_LOST: "));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10274")
    @ParameterizedTest
    @MethodSource("failures")
    @DisplayName("a call without an answer gets an error with its own id and the reason, once, and is not sent again")
    void aCallIsNeverLeftWithoutAnAnswer(Behaviour behaviour, String reason) throws Exception {
        calls = behaviour;

        List<String> answers = answersTo(INITIALIZE, INITIALIZED, CALL);

        assertThat(answers).hasSize(2);
        assertThat(answers.getLast()).startsWith("{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{").contains(reason);
        assertThat(calls()).hasSize(1);
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(HANGS_SECONDS, TimeUnit.SECONDS)) {
                throw new IOException("the test never went on");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }
}
