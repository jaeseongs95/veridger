// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.oauth.TokenResponseBody;
import org.veridger.mcp.support.HttpAnswer;
import org.veridger.mcp.support.McpOAuthServerTest;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.ServletSessions;
import org.veridger.mcp.support.SseStream;
import tools.jackson.databind.json.JsonMapper;
import org.veridger.testing.TestHttp;

/**
 * OAP-05 and OAP-10 over HTTP: {@code /mcp} refuses an access token without {@code mcp:tools} with the RFC 6750
 * {@code insufficient_scope} challenge, a token response carries a refresh token only with {@code offline_access}, and
 * a listening SSE stream opened with an access token ends when its token family is revoked instead of receiving more.
 */
@VeridgerKind("INT")
@McpOAuthServerTest
@RequiredArgsConstructor
class OAuthProtocolServerTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String RESOURCE = "http://127.0.0.1:8765/mcp";
    private static final String REDIRECT = "https://client.example.test/cb";
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-oauth-protocol";
    private static final String END = SseStream.END;
    private static final String REVOCATION = "\"revocation\"";
    private static final Duration DEADLINE = Duration.ofSeconds(30);

    @LocalServerPort
    private int port;

    private final JsonMapper json;
    private final OAuthConsentService consent;
    private final OAuthAdminService admin;
    private final BoundedStreamableServerTransportProvider transport;
    private final ApplicationContext context;

    private final TestHttp http = new TestHttp(DEADLINE);

    private String client() {
        return admin.registerManualClient(new ManualClientCommand("Protocol Client " + UUID.randomUUID(),
                List.of(REDIRECT), OAuthClientAuthMethod.NONE), OWNER).client().clientId();
    }

    private HttpAnswer<String> exchange(String clientId, @Nullable String authorizeScope,
            @Nullable String tokenScope)
            throws Exception {
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(new AuthorizeQuery(clientId, REDIRECT, "code",
                "st", challenge, "S256", RESOURCE, authorizeScope, RESOURCE),
                "oauth:proto-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null), OWNER);
        String location = consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri();
        String code = null;
        for (String pair : URI.create(location).getRawQuery().split("&")) {
            if (pair.startsWith("code=")) {
                code = URLDecoder.decode(pair.substring(5), StandardCharsets.UTF_8);
            }
        }
        Map<String, String> form = new java.util.LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("client_id", clientId);
        form.put("code", Objects.requireNonNull(code));
        form.put("redirect_uri", REDIRECT);
        form.put("code_verifier", VERIFIER);
        if (tokenScope != null) {
            form.put("scope", tokenScope);
        }
        return postForm("/oauth/token", form);
    }

    /** The tokens of a code exchange whose authorization asked for no scope, with {@code tokenScope} on the token request. */
    private TokenResponseBody tokens(String clientId, @Nullable String tokenScope) throws Exception {
        HttpAnswer<String> response = exchange(clientId, null, tokenScope);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readValue(response.body(), TokenResponseBody.class);
    }

    private HttpAnswer<String> postForm(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return HttpAnswer.text(http.send(TestHttp.Request.of("POST", URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .body(body)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0739")
    @Test
    @DisplayName("OAP-05: /mcp answers a token without mcp:tools 403 insufficient_scope with the scope it needs; a token with it opens a session")
    void tokenWithoutMcpToolsIsInsufficientScope(RawHttp rawHttp) throws Exception {
        String clientId = client();
        TokenResponseBody narrowed = tokens(clientId, "offline_access");
        assertThat(narrowed.scope()).isEqualTo("offline_access");

        Reply refused = rawHttp.initialize(Header.bearer(narrowed.accessToken()));
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.header("WWW-Authenticate")).hasValueSatisfying(challenge -> assertThat(challenge)
                .startsWith("Bearer ")
                .contains("error=\"insufficient_scope\"")
                .contains("scope=\"mcp:tools\""));

        TokenResponseBody full = tokens(clientId, null);
        assertThat(full.scope()).isEqualTo("mcp:tools offline_access");
        Reply opened = rawHttp.initializeOnly(Header.bearer(full.accessToken()));
        assertThat(opened.status()).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0737")
    @Test
    @DisplayName("OAP-04: the token response of a grant without offline_access has no refresh_token member")
    void tokenResponseWithoutOfflineAccessHasNoRefreshToken() throws Exception {
        String clientId = client();
        HttpAnswer<String> response = exchange(clientId, "mcp:tools", null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).has("refresh_token")).isFalse();
        assertThat(json.readTree(response.body()).get("scope").stringValue()).isEqualTo("mcp:tools");

        HttpAnswer<String> offline = exchange(clientId, null, null);
        assertThat(json.readTree(offline.body()).get("refresh_token").stringValue()).isNotBlank();
    }

    /** The lines of a listening SSE stream, read on their own thread; {@link #END} after the last one. */
    private BlockingQueue<String> listen(String sessionId, String accessToken) {
        return SseStream.listen(http, port, sessionId, accessToken);
    }

    /** Sends notifications until one arrives on the stream: the stream is then registered as the listening one. */
    private void awaitListening(BlockingQueue<String> lines) throws Exception {
        long deadline = System.nanoTime() + DEADLINE.toNanos();
        int round = 0;
        while (System.nanoTime() < deadline) {
            transport.notifyClients("notifications/tools/list_changed", Map.of("setup", round++)).block();
            String line = lines.poll(100, TimeUnit.MILLISECONDS);
            while (line != null) {
                assertThat(line).isNotEqualTo(END);
                if (line.startsWith("data:") && line.contains("\"setup\"")) {
                    return;
                }
                line = lines.poll();
            }
        }
        throw new AssertionError("the listening stream did not register before the deadline");
    }

    /** The next line that carries a revocation, or {@link #END} when the stream ended first. */
    private static String nextRevocation(BlockingQueue<String> lines) throws InterruptedException {
        while (true) {
            String line = lines.poll(DEADLINE.toSeconds(), TimeUnit.SECONDS);
            if (line == null) {
                throw new AssertionError("the stream neither carried " + REVOCATION + " nor ended before the deadline");
            }
            if (END.equals(line) || line.contains(REVOCATION)) {
                return line;
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0738")
    @Test
    @DisplayName("OAP-10: a listening SSE stream ends when the token family that opened it is revoked; a stream of a live family keeps receiving")
    void listeningStreamEndsAfterRevocation(RawHttp rawHttp) throws Exception {
        String clientId = client();
        TokenResponseBody revoked = tokens(clientId, null);
        TokenResponseBody live = tokens(clientId, null);
        String revokedSession = rawHttp.openSession(Header.bearer(revoked.accessToken()));
        String liveSession = rawHttp.openSession(Header.bearer(live.accessToken()));

        try {
            BlockingQueue<String> revokedStream = listen(revokedSession, revoked.accessToken());
            awaitListening(revokedStream);
            BlockingQueue<String> liveStream = listen(liveSession, live.accessToken());
            awaitListening(liveStream);

            HttpAnswer<String> revocation = postForm("/oauth/revoke", Map.of("client_id", clientId,
                    "token", Objects.requireNonNull(revoked.refreshToken()), "token_type_hint", "refresh_token"));
            assertThat(revocation.statusCode()).isEqualTo(200);

            transport.notifyClients("notifications/tools/list_changed", Map.of("after", "revocation")).block();

            assertThat(nextRevocation(liveStream)).as("the stream of the live family").startsWith("data:");
            assertThat(nextRevocation(revokedStream)).as("the stream of the revoked family").isEqualTo(END);
            assertThat(rawHttp.callTool(revokedSession, "ledger_projects", Map.of(),
                    Header.bearer(revoked.accessToken())).status()).isEqualTo(401);
        } finally {
            // ends the streams and their reading threads; the session of the revoked family has lost its stream already
            rawHttp.delete("/mcp", Header.bearer(live.accessToken()), Header.session(liveSession));
            rawHttp.delete("/mcp", Header.bearer(revoked.accessToken()), Header.session(revokedSession));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0736")
    @Test
    @DisplayName("RES-07: with OAuth on, a request to /mcp without a token, with a wrong opaque or forged JWT-shaped token, or a GET without one is refused with 401 without a cookie and without a servlet session; an OAuth session (initialize, tools/list, its listening SSE stream) works with its Mcp-Session-Id and makes no servlet session either")
    void noRequestToMcpMakesAServletSession(RawHttp rawHttp) throws Exception {
        long before = ServletSessions.created(context);
        String forged = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(
                        "{\"sub\":\"oauth:nobody\"}".getBytes(StandardCharsets.UTF_8)) + ".c2lnbmF0dXJl";
        for (Reply refused : List.of(rawHttp.callToolWithoutSession("ledger_projects", Map.of()),
                rawHttp.callToolWithoutSession("ledger_projects", Map.of(), Header.bearer("not-a-token-0123456789")),
                rawHttp.callToolWithoutSession("ledger_projects", Map.of(), Header.bearer(forged)),
                rawHttp.get("/mcp"))) {
            assertThat(refused.status()).isEqualTo(401);
            assertThat(refused.header("WWW-Authenticate")).hasValueSatisfying(challenge -> assertThat(challenge)
                    .contains("resource_metadata=\"http://127.0.0.1:8765/.well-known/oauth-protected-resource\""));
            assertThat(refused.header("Set-Cookie")).isEmpty();
        }
        assertThat(ServletSessions.created(context)).as("servlet sessions made by the refused requests").isEqualTo(before);

        TokenResponseBody token = tokens(client(), null);
        Header bearer = Header.bearer(token.accessToken());
        Reply initialize = rawHttp.initialize(bearer);
        assertThat(initialize.status()).isEqualTo(200);
        assertThat(initialize.header("Set-Cookie")).isEmpty();
        String sessionId = initialize.header("Mcp-Session-Id").orElseThrow();
        rawHttp.initialized(sessionId, bearer);
        try {
            Reply tools = rawHttp.listTools(sessionId, bearer);
            assertThat(tools.status()).isEqualTo(200);
            assertThat(tools.header("Set-Cookie")).isEmpty();
            assertThat(tools.payload()).contains("ledger_projects");
            awaitListening(listen(sessionId, token.accessToken()));

            assertThat(ServletSessions.created(context)).as("servlet sessions made by the OAuth MCP session")
                    .isEqualTo(before);
        } finally {
            rawHttp.delete("/mcp", bearer, Header.session(sessionId));
        }
    }
}
