// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.ServletSessions;

/**
 * The MCP server keeps no HTTP session (OAuth off, the default installation): no request to {@code /mcp}, refused or
 * served, makes a servlet session or sets a cookie. An MCP session is the {@code Mcp-Session-Id} of the transport, not a
 * servlet session.
 */
@VeridgerKind("INT")
@McpServerTest
@Isolated("counts every servlet session of the server that the test classes share")
@RequiredArgsConstructor
class McpSessionlessRequestTest {

    private final ApplicationContext context;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0730")
    @Test
    @DisplayName("RES-05: with OAuth off, a request to /mcp without the token, with a wrong, malformed or non-bearer credential, or with a cookie is refused (401, or 403 with a cookie) without a cookie and without making a servlet session")
    void refusedRequestsMakeNoSession(RawHttp http) {
        Map<String, Reply> replies = new LinkedHashMap<>();
        long before = ServletSessions.created(context);

        replies.put("POST without a token", http.callToolWithoutSession("ledger_projects", new Calls.Nothing()));
        replies.put("POST with a wrong token", http.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                Header.bearer("not-the-token-0123456789")));
        replies.put("POST with a malformed bearer", http.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                new Header("Authorization", "Bearer not a token")));
        replies.put("POST with basic credentials", http.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                new Header("Authorization", "Basic " + Base64.getEncoder()
                        .encodeToString("agent:secret".getBytes(StandardCharsets.UTF_8)))));
        replies.put("GET without a token", http.get("/mcp"));
        replies.put("POST with a cookie", http.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                new Header("Cookie", "JSESSIONID=0123456789ABCDEF")));

        replies.forEach((request, reply) -> {
            assertThat(reply.status()).as(request).isEqualTo("POST with a cookie".equals(request) ? 403 : 401);
            assertThat(reply.header("Set-Cookie")).as(request).isEmpty();
        });
        assertThat(ServletSessions.created(context)).as("servlet sessions made by the refused requests").isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9658")
    @Test
    @DisplayName("RES-06: with OAuth off, an MCP session of the static bearer token (initialize, tools/list, and the SDK client with its listening SSE stream and a tool call) works with its Mcp-Session-Id and makes no servlet session and no cookie")
    void anAuthenticatedMcpSessionMakesNoServletSession(RawHttp http, Scenario scenario) {
        String reader = scenario.actorWith("reader", "read");
        long before = ServletSessions.created(context);
        Header token = Header.bearer(McpTestSettings.TOKEN);

        Reply initialize = http.initialize(token);
        assertThat(initialize.status()).isEqualTo(200);
        assertThat(initialize.header("Set-Cookie")).isEmpty();
        String sessionId = initialize.header("Mcp-Session-Id").orElseThrow();
        try {
            assertThat(http.initialized(sessionId, token).header("Set-Cookie")).isEmpty();
            Reply tools = http.listTools(sessionId, token);
            assertThat(tools.status()).isEqualTo(200);
            assertThat(tools.header("Set-Cookie")).isEmpty();
            assertThat(tools.payload()).contains("ledger_projects");
        } finally {
            http.delete("/mcp", token, Header.session(sessionId));
        }

        try (McpSession sdk = McpSession.open(context)) {
            assertThat(sdk.sessionId()).isPresent();
            assertThat(sdk.call("ledger_projects", Args.of().with("_hostAttestation", reader)).isError())
                    .isNotEqualTo(Boolean.TRUE);
        }
        assertThat(ServletSessions.created(context)).as("servlet sessions made by the MCP sessions").isEqualTo(before);
    }
}
