// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpConfiguredServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.ProblemBody;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.WriteOutputs.Whoami;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The request size limit (4 KB in this context).
 */
@VeridgerKind("INT")
@McpConfiguredServerTest
class PayloadLimitTest {

    @LocalServerPort
    private int port;

    private static final int OVERSIZE = 10_000;

    private static Calls.IssueSave oversizeSave(Scenario scenario) {
        return Calls.IssueSave.create(scenario.projectId(), "x".repeat(OVERSIZE), Scenario.AUTHOR);
    }

    private static void assertTooLarge(McpSession session, Reply reply) {
        assertThat(reply.status()).isEqualTo(413);
        assertThat(session.mapper().readValue(reply.body(), ProblemBody.class))
                .isEqualTo(new ProblemBody(413, "The request body is too large.", "PAYLOAD_TOO_LARGE"));
    }

    private static void assertNothingWrittenAndStillServing(McpSession session, Scenario scenario) {
        assertThat(Ledger.history(session, scenario.projectId())).isEmpty();
        assertThat(session.ok("ledger_whoami", Calls.Whoami.as(Scenario.AUTHOR), Whoami.class).author())
                .isEqualTo(Scenario.AUTHOR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0941")
    @Test
    @DisplayName("MCW-022: a body above the configured limit is HTTP 413 PAYLOAD_TOO_LARGE, nothing is written, the server keeps serving")
    void anOversizeBodyIsRefused(RawHttp http, McpSession session, Scenario scenario) {
        Reply reply = http.callToolWithoutSession("ledger_issue_save", oversizeSave(scenario),
                Header.bearer(McpTestSettings.TOKEN));

        assertTooLarge(session, reply);
        assertNothingWrittenAndStillServing(session, scenario);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9660")
    @Test
    @DisplayName("MCW-022: a body above the limit on the CI API is HTTP 413 PAYLOAD_TOO_LARGE before the credential "
            + "is looked at, in plain and chunked form; a body within it reaches the endpoint, which refuses the unknown credential")
    void anOversizeCiBodyIsRefusedBeforeItsCredential(RawHttp http, McpSession session) {
        String oversize = "{\"operation_key\":\"ci-oversize\",\"reason\":\"" + "x".repeat(OVERSIZE) + "\"}";
        Header bearer = Header.bearer("vdc_" + "u".repeat(43));

        for (String path : java.util.List.of("/api/ci/tests/sync", "/api/ci/tests/results", "/api/ci/tests/ingest",
                "/api/ci/oidc/exchange")) {
            Reply plain = http.postText(path, oversize, bearer);
            Reply chunked = http.postChunkedText(path, oversize, bearer);
            assertThat(plain.status()).as("%s plain", path).isEqualTo(413);
            assertThat(chunked.status()).as("%s chunked", path).isEqualTo(413);
            assertTooLarge(session, plain);
        }
        assertThat(http.postText("/api/ci/tests/sync", "{\"operation_key\":\"ci-small\"}", bearer).status())
                .isEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0939")
    @Test
    @DisplayName("MCW-026: a chunked body above the limit (no Content-Length) is HTTP 413 PAYLOAD_TOO_LARGE, nothing is written, the server keeps serving")
    void anOversizeChunkedBodyIsRefused(RawHttp http, McpSession session, Scenario scenario) {
        String body = http.toolCallText("ledger_issue_save", oversizeSave(scenario));

        Reply reply = http.postChunkedText("/mcp", body, Header.bearer(McpTestSettings.TOKEN));

        assertTooLarge(session, reply);
        assertNothingWrittenAndStillServing(session, scenario);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0940")
    @Test
    @DisplayName("MCW-026: a chunked body of exactly the limit is accepted and one byte more is refused")
    void theChunkedLimitIsInclusive(RawHttp http) {
        int limit = 4 * 1024;
        String empty = http.toolCallText("ledger_whoami", Calls.Whoami.as(""));
        String atLimit = http.toolCallText("ledger_whoami", Calls.Whoami.as("x".repeat(limit - empty.length())));
        String overLimit = http.toolCallText("ledger_whoami", Calls.Whoami.as("x".repeat(limit - empty.length() + 1)));
        Header bearer = Header.bearer(McpTestSettings.TOKEN);

        assertThat(atLimit.length()).isEqualTo(limit);
        assertThat(http.postChunkedText("/mcp", atLimit, bearer).status()).isNotEqualTo(413);
        assertThat(http.postChunkedText("/mcp", overLimit, bearer).status()).isEqualTo(413);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0938")
    @Test
    @DisplayName("MCC-019: an oversize frame inside a session is a client error, writes nothing and the session keeps serving")
    void anOversizeFrameInASessionIsAnError(RawHttp http, McpSession session, Scenario scenario) {
        Header bearer = Header.bearer(McpTestSettings.TOKEN);
        String sessionId = http.openSession(bearer);
        try {
            Reply oversize = http.callTool(sessionId, "ledger_issue_save", oversizeSave(scenario), bearer);
            Reply after = http.callTool(sessionId, "ledger_whoami", Calls.Whoami.as(Scenario.AUTHOR), bearer);

            assertThat(oversize.status()).isEqualTo(413);
            assertThat(Ledger.history(session, scenario.projectId())).isEmpty();
            assertThat(after.status()).isEqualTo(200);
            assertThat(session.read(http.toolResult(after), Whoami.class).author()).isEqualTo(Scenario.AUTHOR);
            assertThat(http.response(after).error()).isNull();
        } finally {
            http.delete("/mcp", bearer, Header.session(sessionId));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9518")
    @Test
    @DisplayName("SEC-MCP-02: /healthz is outside RequestSizeFilter so an unauthenticated oversized request does not return 413")
    void mcp02_healthzDoesNotBufferChunkedBodies() throws IOException {
        // a chunk over the limit
        String raw = sendRawHttp("GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                + Integer.toHexString(OVERSIZE) + "\r\n" + "x".repeat(OVERSIZE) + "\r\n0\r\n\r\n");
        assertThat(raw).startsWith("HTTP/1.1 200 ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9519")
    @Test
    @DisplayName("SEC-MCP-04: oversized or invalid-charset POST /mcp with Accept: text/event-stream returns 413/415 application/problem+json (never 406)")
    void mcp04_oversizedRequestWithSseAcceptReturns413ProblemJson() throws IOException {
        String bigBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"pad\":\""
                + "x".repeat(OVERSIZE) + "\"}}";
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

    private String sendRawHttp(String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(in.readAllBytes())).toString();
        }
    }
}
