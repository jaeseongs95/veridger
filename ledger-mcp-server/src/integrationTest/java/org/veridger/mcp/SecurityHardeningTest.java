// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpStreamableServerSession;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.support.SseStream;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;

/**
 * Regression tests for v4.3.1 MCP server security fixes:
 * MCP-02 (/healthz excluded from RequestSizeFilter), MCP-03 (BoundedStreamableServerTransportProvider atomic
 * maxSessions + POST-only session survival across keep-alive ticks), MCP-04 (413 application/problem+json even with
 * Accept: text/event-stream), and MCP-05 (/healthz Origin enforcement + duplicate Origin header rejection).
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=security-hardening",
    "ledger.mcp.max-request-size=512B",
    "ledger.mcp.max-sessions=3",
    "ledger.mcp.session-idle-timeout=5s",
    "ledger.mcp.keep-alive-interval=100ms",
    "ledger.mcp.allowed-origins=https://allowed.example"
})
@ResourceLock(SharedResources.SERVER_START)
class SecurityHardeningTest {

    private static final Header BEARER = Header.bearer(McpTestSettings.TOKEN);
    private static final Duration KEEP_ALIVE_DEADLINE = Duration.ofSeconds(10);
    private static final String END = SseStream.END;

    private final HttpClient sse = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15)).build();

    @LocalServerPort
    private int port;

    @Autowired
    private BoundedStreamableServerTransportProvider transport;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9518")
    @Test
    @DisplayName("SEC-MCP-02: /healthz is outside RequestSizeFilter so an unauthenticated oversized request does not return 413")
    void mcp02_healthzDoesNotBufferChunkedBodies() throws IOException {
        // a chunk of 1000 bytes is over the limit of 512 bytes that the server of this class has
        String raw = sendRawHttp("GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                + Integer.toHexString(1000) + "\r\n" + "x".repeat(1000) + "\r\n0\r\n\r\n");
        assertThat(raw).startsWith("HTTP/1.1 200 ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9519")
    @Test
    @DisplayName("SEC-MCP-04: oversized or invalid-charset POST /mcp with Accept: text/event-stream returns 413/415 application/problem+json (never 406)")
    void mcp04_oversizedRequestWithSseAcceptReturns413ProblemJson() throws IOException {
        String bigBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"pad\":\""
                + "x".repeat(700) + "\"}}";
        String raw = sendRawHttp("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nAuthorization: Bearer " + McpTestSettings.TOKEN
                + "\r\nAccept: text/event-stream\r\nContent-Type: application/json\r\nContent-Length: "
                + bigBody.length() + "\r\nConnection: close\r\n\r\n" + bigBody);
        assertThat(raw).startsWith("HTTP/1.1 413 ");
        assertThat(raw).containsIgnoringCase("application/problem+json").contains("PAYLOAD_TOO_LARGE");

        String smallBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}";
        String badCharset = sendRawHttp("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nAuthorization: Bearer " + McpTestSettings.TOKEN
                + "\r\nAccept: text/event-stream\r\nContent-Type: application/json; charset=no-such-charset-xyz\r\nContent-Length: "
                + smallBody.length() + "\r\nConnection: close\r\n\r\n" + smallBody);
        assertThat(badCharset).startsWith("HTTP/1.1 415 ");
        assertThat(badCharset).containsIgnoringCase("application/problem+json");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9520")
    @Test
    @DisplayName("SEC-MCP-05: /healthz rejects disallowed browser Origin and duplicate Origin headers (401 anonymous, 403 authenticated)")
    void mcp05_originValidationCoversHealthzAndDuplicateHeaders(RawHttp http) throws IOException {
        // Non-browser caller without Origin still reaches /healthz
        Reply noOrigin = http.get("/healthz");
        assertThat(noOrigin.status()).isEqualTo(200);

        // Disallowed Origin on /healthz is rejected (401 anonymous, 403 authenticated)
        Reply evilHealthzAnon = http.get("/healthz", new Header("Origin", "https://evil.example"));
        assertThat(evilHealthzAnon.status()).isEqualTo(401);
        Reply evilHealthzAuth = http.get("/healthz", BEARER, new Header("Origin", "https://evil.example"));
        assertThat(evilHealthzAuth.status()).isEqualTo(403);

        // Allowed single Origin on /healthz is permitted
        Reply okHealthz = http.get("/healthz", new Header("Origin", "https://allowed.example"));
        assertThat(okHealthz.status()).isEqualTo(200);

        // Duplicate Origin headers (first allowed, second evil) must be rejected (401 anonymous, 403 authenticated)
        String dupRawAnon = sendRawHttp("GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nOrigin: https://allowed.example\r\nOrigin: https://evil.example\r\nConnection: close\r\n\r\n");
        assertThat(dupRawAnon).startsWith("HTTP/1.1 401 ");
        String dupRawAuth = sendRawHttp("GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nAuthorization: Bearer " + McpTestSettings.TOKEN
                + "\r\nOrigin: https://allowed.example\r\nOrigin: https://evil.example\r\nConnection: close\r\n\r\n");
        assertThat(dupRawAuth).startsWith("HTTP/1.1 403 ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9521")
    @Test
    @DisplayName("SEC-MCP-03: a session that is still being created takes a place of maxSessions, so with two open and a third in creation a fourth initialize is 503; the third then opens, and POST-only sessions survive keep-alive ticks")
    void mcp03_atomicMaxSessionsAndPostOnlySurvival(RawHttp http) throws Exception {
        List<String> opened = new ArrayList<>();
        try {
            opened.add(openedBy(http.initialize(BEARER)));
            opened.add(openedBy(http.initialize(BEARER)));
            opened.add(openedBy(whileInCreation(() -> http.initialize(BEARER),
                    () -> assertThat(http.initialize(BEARER).status()).isEqualTo(503))));
            assertThat(transport.activeSessionCount()).isEqualTo(3);

            // The first session opens its listening stream three times. Each time the scheduler sends it a ping, which
            // this client never answers, so the failed ping releases the stream: three rounds are three ticks, seen on
            // the wire, and the two POST-only sessions without a stream must stay alive across them
            assertThat(http.initialized(opened.getFirst(), BEARER).status()).isEqualTo(202);
            for (int tick = 1; tick <= 3; tick++) {
                BlockingQueue<String> lines = listen(opened.getFirst());
                long deadline = System.nanoTime() + KEEP_ALIVE_DEADLINE.toNanos();
                boolean pinged = false;
                String line;
                do {
                    line = lines.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                    assertThat(line).as("tick %d: the listening stream ends after its ping", tick).isNotNull()
                            .doesNotStartWith("failure:");
                    pinged |= line.startsWith("data:") && line.contains("\"method\":\"ping\"");
                } while (!END.equals(line));
                assertThat(pinged).as("tick %d: a keep-alive ping came before the stream was released", tick).isTrue();
            }
            for (String session : opened) {
                assertThat(http.listTools(session, BEARER).status()).isEqualTo(200);
            }
        } finally {
            for (String session : opened) {
                http.delete("/mcp", BEARER, Header.session(session));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9522")
    @Test
    @DisplayName("SEC-MCP-06: cookie-less POST /mcp without Bearer is 401, while cookie-bearing POST /mcp without CSRF token is 403")
    void mcp06_csrfEnforcedWhenCookiesPresentAndBearerRequiredWithoutCookies(RawHttp http) throws IOException {
        Reply anonNoCookie = http.initialize();
        assertThat(anonNoCookie.status()).isEqualTo(401);

        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}";
        String cookiePost = sendRawHttp("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: ambient=1\r\nContent-Type: application/json\r\nContent-Length: "
                + body.length() + "\r\nConnection: close\r\n\r\n" + body);
        assertThat(cookiePost).startsWith("HTTP/1.1 403 ");
    }

    private static String openedBy(Reply reply) {
        assertThat(reply.status()).isEqualTo(200);
        return reply.header("Mcp-Session-Id").orElseThrow();
    }

    /**
     * Sends {@code initialize}, holds the creation of its session, which was admitted by then, while {@code meanwhile} runs, and
     * lets the session be created; the answer to {@code initialize}.
     */
    private Reply whileInCreation(Callable<Reply> initialize, Runnable meanwhile) throws Exception {
        McpStreamableServerSession.Factory real = (McpStreamableServerSession.Factory) Objects.requireNonNull(
                ReflectionTestUtils.getField(transport, "sessionFactory"));
        CountDownLatch creating = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        transport.setSessionFactory(request -> {
            // only this one is held
            transport.setSessionFactory(real);
            creating.countDown();
            awaitRelease(release);
            return real.startSession(request);
        });
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Reply> held = pool.submit(initialize);
            try {
                assertThat(creating.await(10, TimeUnit.SECONDS)).as("the session is being created").isTrue();
                meanwhile.run();
            } finally {
                release.countDown();
            }
            return held.get(30, TimeUnit.SECONDS);
        } finally {
            transport.setSessionFactory(real);
        }
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the creation of the session was not released");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the creation of the session was held", interrupted);
        }
    }

    /**
     * The lines of the listening SSE stream of the session, read on their own thread; {@link #END} after the last. The
     * stream ends when the session is deleted or its stream released.
     */
    private BlockingQueue<String> listen(String sessionId) {
        return SseStream.listen(sse, port, sessionId, McpTestSettings.TOKEN, KEEP_ALIVE_DEADLINE);
    }

    private String sendRawHttp(String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            return StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(in.readAllBytes())).toString();
        }
    }
}
