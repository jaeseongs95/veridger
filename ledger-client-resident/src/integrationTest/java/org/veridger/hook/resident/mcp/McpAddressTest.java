// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;
import org.veridger.hook.resident.mcp.RunningProgram.Agent;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.Wire;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The MCP address of the agents: what reaches the server, what comes back, and who is let in. */
@VeridgerKind("INT")
@ExtendWith(OutputCaptureExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class McpAddressTest {

    private static final String TOKEN = "the-token-of-the-server";
    private static final String CALL = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"note\":\"한글\"}";

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();
    @AutoClose
    private final RunningProgram program;
    @AutoClose
    private final FakeServer server = new FakeServer();
    private Agent agent;

    McpAddressTest(@TempDir Path home) throws Exception {
        program = RunningProgram.start(RunningProgram.state(home));
        agent = program.connect(server.address("/mcp"), TOKEN);
    }

    /** One test connects the PC with a server that is not there; the server keeps the calls of the test before. */
    @BeforeEach
    void connectWithTheServer() {
        server.answers((_, _) -> {
        });
        agent = program.connect(server.address("/mcp"), TOKEN);
    }

    // ---- the request and the answer ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10152")
    @Test
    @DisplayName("a request reaches the server as the agent sent it, but with the token of the server and without the cookies, and the status, the headers and the packed body of the answer come back as they are, but without a cookie")
    void aCallGoesToTheServerAndItsAnswerComesBack(CapturedOutput log) throws Exception {
        byte[] packed = {31, -117, 8, 0, 1, 2, 3};
        server.answers((_, response) -> {
            response.setStatus(202);
            response.setContentType("application/json");
            response.setHeader("Content-Encoding", "gzip");
            response.setHeader(FakeServer.SESSION_HEADER, "session-2");
            response.setHeader("Set-Cookie", "a=1");
            response.getOutputStream().write(packed);
        });

        HttpResponse<byte[]> answer = http.send(agent.request().header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").header("Accept-Encoding", "gzip")
                .header(FakeServer.SESSION_HEADER, "session-1").header("Cookie", "a=1").POST(BodyPublishers.ofString(CALL)).build(),
                BodyHandlers.ofByteArray());

        // an answer that did not come from the handler of the server leaves nothing received: say what came instead first
        assertThat(server.received()).as(() -> whatCameBack(answer.statusCode(), new String(answer.body(), StandardCharsets.UTF_8), log))
                .hasSize(1);
        FakeServer.Received call = server.received().getFirst();
        assertThat(call.method()).isEqualTo("POST");
        assertThat(call.path()).isEqualTo("/mcp");
        assertThat(call.body()).asString(StandardCharsets.UTF_8).isEqualTo(CALL);
        assertThat(call.headers()).containsEntry("Authorization", "Bearer " + TOKEN).containsEntry(FakeServer.SESSION_HEADER, "session-1")
                .containsEntry("Content-Type", "application/json").containsEntry("Accept", "application/json, text/event-stream")
                .containsEntry("Accept-Encoding", "gzip").doesNotContainKey("Cookie");
        // the server is asked for itself, not for the address the agent used; over a connection that an earlier test has
        // already brought to HTTP/2 that is the :authority, and there is no Host header
        assertThat(call.authority()).isEqualTo(server.address("/").getAuthority());
        assertThat(answer.statusCode()).isEqualTo(202);
        assertThat(answer.body()).isEqualTo(packed);
        assertThat(answer.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(answer.headers().firstValue("Content-Encoding")).contains("gzip");
        assertThat(answer.headers().firstValue(FakeServer.SESSION_HEADER)).contains("session-2");
        assertThat(answer.headers().firstValue("Set-Cookie")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10153")
    @Test
    @DisplayName("a header that the agent names as one of its connection does not go on to the server, and the others do")
    void theHeadersOfTheConnectionStayBehind() throws Exception {
        server.answers((_, _) -> {
        });

        assertThat(raw(List.of("Host: 127.0.0.1", "Authorization: " + agent.authorization(),
                "Connection: close, X-Of-The-Connection", "X-Of-The-Connection: 1", "X-Of-The-Call: 1"))).isEqualTo(200);

        assertThat(server.received().getFirst().headers()).containsKey("X-Of-The-Call").doesNotContainKey("X-Of-The-Connection");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10240")
    @Test
    @DisplayName("a method that the MCP transport does not have is refused with 405 and the methods it has, and nothing reaches the server")
    void anotherMethodIsRefused() throws Exception {
        HttpResponse<Void> answer = http.send(agent.request().PUT(BodyPublishers.ofString(CALL)).build(), BodyHandlers.discarding());

        assertThat(answer.statusCode()).isEqualTo(405);
        assertThat(answer.headers().firstValue("Allow").orElseThrow().split(", ")).containsExactlyInAnyOrder("GET", "POST", "DELETE");
        assertThat(server.received()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10154")
    @Test
    @DisplayName("an answer that came over HTTP/2 reaches the agent as an answer of HTTP/1.1, without the pseudo-headers")
    void anAnswerOfHttp2IsPassedOn(CapturedOutput log) throws Exception {
        server.answers((_, response) -> response.setStatus(204));

        HttpResponse<String> answer = http.send(agent.request().DELETE().build(), BodyHandlers.ofString());

        assertThat(answer.statusCode()).as(() -> whatCameBack(answer.statusCode(), answer.body(), log)).isEqualTo(204);
        assertThat(server.received().getFirst().protocol()).as("the server was asked over HTTP/2").isEqualTo("HTTP/2.0");
        assertThat(server.received().getFirst().method()).isEqualTo("DELETE");
        // the HTTP client of Java leaves such a line out without a word, other clients refuse the answer
        assertThat(rawAnswer("DELETE /mcp", List.of("Host: 127.0.0.1", "Authorization: " + agent.authorization()), Reader::readAllAsString))
                .doesNotContain("\r\n:");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10155")
    @Test
    @DisplayName("a redirect of the server is the answer of the agent and is not followed, so the token goes to the saved address only")
    void aRedirectIsNotFollowed() throws Exception {
        URI elsewhere = server.address("/elsewhere");
        server.answers((_, response) -> {
            response.setStatus(307);
            response.setHeader("Location", elsewhere.toString());
        });

        HttpResponse<Void> answer = http.send(agent.request().POST(BodyPublishers.ofString(CALL)).build(), BodyHandlers.discarding());

        assertThat(answer.statusCode()).isEqualTo(307);
        assertThat(server.received()).extracting(FakeServer.Received::path).containsExactly("/mcp");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10249")
    @Test
    @DisplayName("a request with a larger body than a hook call can have is refused with 413 and one that declares no length with 411, however small it is; nothing of them reaches the server")
    void aBodyThatIsTooLargeOrHasNoLengthIsRefused() throws Exception {
        assertThat(raw(List.of("Host: 127.0.0.1", "Authorization: " + agent.authorization(),
                "Content-Length: " + (Wire.MAX_REQUEST_BYTES + 1L)))).as("before the body is read").isEqualTo(413);

        // a publisher of parts knows no length, so the client sends the body in chunks
        HttpResponse<Void> answer = http.send(agent.request().POST(BodyPublishers.ofByteArrays(
                List.of(CALL.getBytes(StandardCharsets.UTF_8)))).build(), BodyHandlers.discarding());
        assertThat(answer.statusCode()).isEqualTo(411);

        assertThat(server.received()).isEmpty();
    }

    // ---- streams ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10156")
    @Test
    @DisplayName("each event of a stream reaches the agent when the server sends it, not when the stream ends")
    void anEventComesWhenItIsSent() throws Exception {
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch firstArrived = new CountDownLatch(1);
        server.answers((_, response) -> {
            response.setContentType("text/event-stream");
            OutputStream out = response.getOutputStream();
            response.flushBuffer();
            await(begun);
            out.write("data: 1\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            await(firstArrived);
            out.write("data: 2\n\n".getBytes(StandardCharsets.UTF_8));
        });

        HttpResponse<InputStream> answer = http.send(agent.request().GET().build(), BodyHandlers.ofInputStream());

        begun.countDown();
        try (InputStream events = answer.body()) {
            assertThat(events.readNBytes(9)).asString(StandardCharsets.UTF_8).isEqualTo("data: 1\n\n");
            firstArrived.countDown();
            assertThat(events.readAllBytes()).asString(StandardCharsets.UTF_8).isEqualTo("data: 2\n\n");
        }
        assertThat(answer.headers().firstValue("Content-Type")).contains("text/event-stream");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10157")
    @Test
    @DisplayName("when the agent leaves a stream that has no end, the program leaves it at the server too")
    void aStreamThatTheAgentLeftEndsAtTheServer() throws Exception {
        CountDownLatch left = new CountDownLatch(1);
        server.answers((_, response) -> {
            response.setContentType("text/event-stream");
            OutputStream out = response.getOutputStream();
            try {
                while (left.getCount() > 0) {
                    out.write("data: 1\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (IOException ended) {
                left.countDown();
                throw ended;
            }
        });

        HttpResponse<InputStream> answer = http.send(agent.request().GET().build(), BodyHandlers.ofInputStream());
        try (InputStream events = answer.body()) {
            assertThat(events.readNBytes(9)).asString(StandardCharsets.UTF_8).isEqualTo("data: 1\n\n");
        }

        boolean ended = left.await(RunningProgram.HANGS.toSeconds(), TimeUnit.SECONDS);
        // ends the loop of the server in the failed case too
        left.countDown();
        assertThat(ended).as("the stream ended at the server").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10158")
    @Test
    @DisplayName("when the answer of the server breaks off, the agent gets the part that came, nothing else, and a connection that ends too early")
    void anAnswerThatBreaksOffIsNoCompleteAnswer() throws Exception {
        CountDownLatch partArrived = new CountDownLatch(1);
        ByteArrayOutputStream came = new ByteArrayOutputStream();
        boolean complete = true;
        try (FakeServer breaking = FakeServer.ofHttp1()) {
            breaking.answers((_, response) -> {
                response.setContentType("application/json");
                response.getOutputStream().write("{\"part\":".getBytes(StandardCharsets.UTF_8));
                response.flushBuffer();
                await(partArrived);
                throw new ClientAbortException("the server goes away");
            });
            agent = program.connect(breaking.address("/mcp"), TOKEN);
            HttpResponse<InputStream> answer = http.send(agent.request().POST(BodyPublishers.ofString(CALL)).build(),
                    BodyHandlers.ofInputStream());
            try (InputStream body = answer.body()) {
                came.write(body.readNBytes(8));
                partArrived.countDown();
                for (int next = body.read(); next >= 0; next = body.read()) {
                    came.write(next);
                }
            } catch (IOException brokenOff) {
                complete = false;
            }
        }
        assertThat(came.toString(StandardCharsets.UTF_8)).isEqualTo("{\"part\":");
        assertThat(complete).as("the agent takes the answer for complete").isFalse();
    }

    // ---- no answer of the server ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10159")
    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "NOT_CONNECTED")
    @DisplayName("a call that gets no answer is answered with the reason: the server is not there, it took the call and fell silent, or it refuses the token, which no answer names")
    void aCallWithoutAnAnswerSaysWhy(McpFailures.Kind kind) throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress()); Socket nobody = new Socket()) {
            // a port that is taken and that nobody listens at
            nobody.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            Thread.ofVirtual().start(() -> hangUpOnEveryCall(silent));
            server.answers((_, response) -> response.setStatus(401));
            URI address = switch (kind) {
                case SERVER_UNREACHABLE -> URI.create("http://127.0.0.1:" + nobody.getLocalPort() + "/mcp");
                case SERVER_ANSWER_LOST -> URI.create("http://127.0.0.1:" + silent.getLocalPort() + "/mcp");
                case SERVER_TOKEN_REFUSED -> server.address("/mcp");
                case NOT_CONNECTED -> throw new AssertionError("a connected PC never says so");
            };
            agent = program.connect(address, TOKEN);

            HttpResponse<String> answer = http.send(agent.request().POST(BodyPublishers.ofString(CALL)).build(),
                    BodyHandlers.ofString());

            assertThat(answer.statusCode()).isEqualTo(200);
            JsonNode body = JsonMapper.builder().build().readTree(answer.body());
            assertThat(body.path("id").asInt()).isEqualTo(7);
            assertThat(body.path("error").path("message").asString()).startsWith(kind.name() + ": ").doesNotContain(TOKEN);
        }
    }

    /** Takes each connection, reads the begin of a request and ends the connection, until the socket is closed. */
    private static void hangUpOnEveryCall(ServerSocket socket) {
        while (!socket.isClosed()) {
            try (Socket call = socket.accept()) {
                call.getInputStream().skipNBytes(1);
            } catch (IOException closed) {
                return;
            }
        }
    }

    // ---- who is let in ----

    static Stream<Arguments> refused() {
        return Stream.of(
                refused("no secret", 401, _ -> List.of("Host: 127.0.0.1")),
                refused("another secret", 401, _ -> List.of("Host: 127.0.0.1", "Authorization: Basic " + Base64.getEncoder()
                        .encodeToString(("hook:" + ResidentAddress.newSecret()).getBytes(StandardCharsets.UTF_8)))),
                refused("the token of the server", 401, _ -> List.of("Host: 127.0.0.1", "Authorization: Bearer " + TOKEN)),
                refused("a page in a browser", 403, agent -> List.of("Host: 127.0.0.1",
                        "Authorization: " + agent.authorization(), "Origin: " + agent.url().resolve("/"))));
    }

    private static Arguments refused(String name, int status, Function<Agent, List<String>> headers) {
        return Arguments.argumentSet(name, status, headers);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10160")
    @ParameterizedTest
    @MethodSource("refused")
    @DisplayName("a request without the secret of the program gets 401, one of a web page gets 403 even with the secret, and nothing of it reaches the server")
    void whoIsNotAnAgentIsRefused(int status, Function<Agent, List<String>> headers) throws Exception {
        server.answers((_, _) -> {
        });

        assertThat(raw(headers.apply(agent))).isEqualTo(status);

        assertThat(server.received()).isEmpty();
    }

    /** The answer to the agent and what was logged: it tells who gave the answer, the server or the program, and why. */
    private static String whatCameBack(int status, String body, CapturedOutput log) {
        return "the answer was " + status + " " + body + "; the log:\n" + log.getAll();
    }

    /** The status of a message without a body and with exactly these headers, at the port of the program. */
    private int raw(List<String> headers) throws IOException {
        // the first line alone: after a refusal the program may wait for the body that the request declared before it closes
        return Integer.parseInt(rawAnswer("POST /mcp", headers, BufferedReader::readLine).split(" ", 3)[1]);
    }

    /** Reads what is asked for of an answer. */
    @FunctionalInterface
    private interface AnswerPart {
        String of(BufferedReader answer) throws IOException;
    }

    private String rawAnswer(String request, List<String> headers, AnswerPart part) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", agent.url().getPort())) {
            socket.setSoTimeout((int) RunningProgram.HANGS.toMillis());
            String text = request + " HTTP/1.1\r\n" + String.join("\r\n", headers)
                    + (headers.stream().anyMatch(header -> header.startsWith("Connection:")) ? "" : "\r\nConnection: close")
                    + (headers.stream().anyMatch(header -> header.startsWith("Content-Length:")) ? "" : "\r\nContent-Length: 0")
                    + "\r\n\r\n";
            socket.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
            return part.of(new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)));
        }
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(RunningProgram.HANGS.toSeconds(), TimeUnit.SECONDS)) {
                throw new IOException("the test never went on");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }
}
