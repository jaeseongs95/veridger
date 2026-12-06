// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.mcp.oauth.OAuthTokenController.TokenResponseBody;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import tools.jackson.databind.json.JsonMapper;

/**
 * OAP-04 and OAP-05 over HTTP: {@code /mcp} refuses an access token without {@code mcp:tools} with the RFC 6750
 * {@code insufficient_scope} challenge, and a token response carries a refresh token only with {@code offline_access}.
 */
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=mcp-oauth-protocol",
    "ledger.mcp.oauth.enabled=true",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize"
})
class OAuthProtocolServerTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String RESOURCE = "http://127.0.0.1:8765/mcp";
    private static final String REDIRECT = "https://client.example.test/cb";
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-oauth-protocol";

    @TempDir
    static Path oauthKeyDir;

    @DynamicPropertySource
    static void registerOAuthKeyDirectory(DynamicPropertyRegistry registry) {
        registry.add("ledger.mcp.oauth.key-directory", () -> oauthKeyDir.resolve("keys").toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private OAuthConsentService consent;

    @Autowired
    private OAuthAdminService admin;

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15)).build();

    private String client() {
        return admin.registerManualClient(new ManualClientCommand("Protocol Client " + UUID.randomUUID(),
                List.of(REDIRECT), OAuthClientAuthMethod.NONE), OWNER).client().clientId();
    }

    private HttpResponse<String> exchange(String clientId, String authorizeScope, String tokenScope)
            throws Exception {
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(new AuthorizeQuery(clientId, REDIRECT, "code",
                "st", challenge, "S256", RESOURCE, authorizeScope, RESOURCE),
                "oauth:proto-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null, null), OWNER);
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
        form.put("code", code);
        form.put("redirect_uri", REDIRECT);
        form.put("code_verifier", VERIFIER);
        if (tokenScope != null) {
            form.put("scope", tokenScope);
        }
        return postForm("/oauth/token", form);
    }

    private TokenResponseBody tokens(String clientId, String authorizeScope, String tokenScope) throws Exception {
        HttpResponse<String> response = exchange(clientId, authorizeScope, tokenScope);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readValue(response.body(), TokenResponseBody.class);
    }

    private HttpResponse<String> postForm(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("OAP-05: /mcp answers a token without mcp:tools 403 insufficient_scope with the scope it needs; a token with it opens a session")
    void tokenWithoutMcpToolsIsInsufficientScope(RawHttp rawHttp) throws Exception {
        String clientId = client();
        TokenResponseBody narrowed = tokens(clientId, null, "offline_access");
        assertThat(narrowed.scope()).isEqualTo("offline_access");

        Reply refused = rawHttp.initialize(Header.bearer(narrowed.accessToken()));
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.header("WWW-Authenticate")).hasValueSatisfying(challenge -> assertThat(challenge)
                .startsWith("Bearer ")
                .contains("error=\"insufficient_scope\"")
                .contains("scope=\"mcp:tools\""));

        TokenResponseBody full = tokens(clientId, null, null);
        assertThat(full.scope()).isEqualTo("mcp:tools offline_access");
        Reply opened = rawHttp.initialize(Header.bearer(full.accessToken()));
        assertThat(opened.status()).isEqualTo(200);
    }

    @Test
    @DisplayName("OAP-04: the token response of a grant without offline_access has no refresh_token member")
    void tokenResponseWithoutOfflineAccessHasNoRefreshToken() throws Exception {
        String clientId = client();
        HttpResponse<String> response = exchange(clientId, "mcp:tools", null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).has("refresh_token")).isFalse();
        assertThat(json.readTree(response.body()).get("scope").stringValue()).isEqualTo("mcp:tools");

        HttpResponse<String> offline = exchange(clientId, null, null);
        assertThat(json.readTree(offline.body()).get("refresh_token").stringValue()).isNotBlank();
    }
}
