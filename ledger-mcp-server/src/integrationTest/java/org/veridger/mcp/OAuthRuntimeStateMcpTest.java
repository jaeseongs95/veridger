// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.mcp.oauth.RegistrationResponseBody;
import org.veridger.mcp.oauth.TokenResponseBody;
import org.veridger.mcp.support.McpOAuthServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.OAuthRows;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.testing.TestHttp;
import org.veridger.testplatform.database.StoredRows;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies MCP server enforcement of DB-backed {@code oauth_setting} runtime states ({@code ON}, {@code PAUSED},
 * {@code OFF}) without restart, including existing token preservation across {@code OFF -> ON} and static agent-token
 * continuity.
 */
@VeridgerKind("INT")
@McpOAuthServerTest
@RequiredArgsConstructor
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class OAuthRuntimeStateMcpTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String RESOURCE = "http://127.0.0.1:8765/mcp";
    private static final String REDIRECT = "http://127.0.0.1:51299/oauth/callback";
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-runtime-state";
    private static final YamlCeiling CEILING = new YamlCeiling(true, true, 100, Duration.ofDays(7));

    @LocalServerPort
    private int port;

    private final OAuthSettingService settings;
    private final OAuthEndpointPolicy endpointPolicy;
    private final OAuthAdminService admin;
    private final OAuthConsentService consent;
    private final JsonMapper json;
    private final TestSql jdbc;

    private final List<String> registered = new ArrayList<>();

    @AfterEach
    void forgetTheClients() {
        registered.forEach(clientId -> OAuthRows.forget(jdbc, clientId));
    }

    /** The client of an answer that registered one, which is removed after the test. */
    private RegistrationResponseBody registered(Reply answer) {
        assertThat(answer.status()).isEqualTo(201);
        RegistrationResponseBody client = json.readValue(answer.body(), RegistrationResponseBody.class);
        registered.add(client.clientId());
        return client;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0568")
    @Test
    @DisplayName("PAUSED rejects new DCR and code exchange while keeping refresh/access tokens live; OFF returns 404 and rejects OAuth bearer while preserving data for ON")
    void pausedAndOffTransitionsWithoutRestart(RawHttp http) throws Exception {
        try {
            // Ensure ON state and obtain a live DCR client + access/refresh token pair
            settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, true, 100, "7d", List.of()),
                    OAuthSettingService.shown(settings.readStored()), CEILING, OWNER, () -> { });
            endpointPolicy.invalidateCache();

            String dcrBody = "{\"client_name\":\"Runtime Client\",\"redirect_uris\":[\"" + REDIRECT + "\"]}";
            Reply regOn = http.postText("/oauth/register", dcrBody);
            RegistrationResponseBody client = registered(regOn);

            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
            String code1 = approveAndComplete(client.clientId(), challenge, "oauth:rt-1");
            Reply tokOn = postForm("/oauth/token", Map.of(
                    "grant_type", "authorization_code",
                    "code", code1,
                    "redirect_uri", REDIRECT,
                    "client_id", client.clientId(),
                    "code_verifier", VERIFIER,
                    "resource", RESOURCE));
            assertThat(tokOn.status()).isEqualTo(200);
            TokenResponseBody issued = json.readValue(tokOn.body(), TokenResponseBody.class);

            // Access token works on /mcp when ON (non-401; MCP initialize payload returns 200)
            assertThat(mcpInitializeStatus(http, issued.accessToken())).isEqualTo(200);

            // Switch to PAUSED
            String code2 = approveAndComplete(client.clientId(), challenge, "oauth:rt-2");
            settings.narrowOperationalState(OAuthOperationalState.PAUSED, OWNER);
            endpointPolicy.invalidateCache();

            // PAUSED rejects DCR and authorization_code exchange with 503 temporarily_unavailable
            Reply regPaused = http.postText("/oauth/register", dcrBody);
            assertThat(regPaused.status()).isEqualTo(503);
            assertThat(regPaused.body()).contains("temporarily_unavailable");

            Reply codePaused = postForm("/oauth/token", Map.of(
                    "grant_type", "authorization_code",
                    "code", code2,
                    "redirect_uri", REDIRECT,
                    "client_id", client.clientId(),
                    "code_verifier", VERIFIER,
                    "resource", RESOURCE));
            assertThat(codePaused.status()).isEqualTo(503);
            assertThat(codePaused.body()).contains("temporarily_unavailable");

            // PAUSED keeps existing access token and refresh_token working!
            assertThat(mcpInitializeStatus(http, issued.accessToken())).isEqualTo(200);
            Reply refreshed = postForm("/oauth/token", Map.of(
                    "grant_type", "refresh_token",
                    "refresh_token", Objects.requireNonNull(issued.refreshToken()),
                    "client_id", client.clientId(),
                    "resource", RESOURCE));
            assertThat(refreshed.status()).isEqualTo(200);
            TokenResponseBody afterRefresh = json.readValue(refreshed.body(), TokenResponseBody.class);

            // Switch to OFF
            settings.narrowOperationalState(OAuthOperationalState.OFF, OWNER);
            endpointPolicy.invalidateCache();

            // OFF returns 404 on register, token, revoke, discovery and 401 on OAuth bearer
            assertThat(http.postText("/oauth/register", dcrBody).status()).isEqualTo(404);
            assertThat(postForm("/oauth/token", Map.of(
                    "grant_type", "refresh_token",
                    "refresh_token", Objects.requireNonNull(afterRefresh.refreshToken()),
                    "client_id", client.clientId())).status()).isEqualTo(404);
            assertThat(postForm("/oauth/revoke", Map.of(
                    "token", Objects.requireNonNull(afterRefresh.refreshToken()),
                    "client_id", client.clientId())).status()).isEqualTo(404);
            assertThat(http.get("/.well-known/oauth-authorization-server").status()).isEqualTo(404);
            assertThat(http.get("/.well-known/oauth-protected-resource").status()).isEqualTo(404);
            assertThat(mcpInitializeStatus(http, afterRefresh.accessToken())).isEqualTo(401);
            // Static agent token STILL works when OAuth is OFF!
            assertThat(mcpInitializeStatus(http, McpTestSettings.TOKEN)).isEqualTo(200);

            // Switch back to ON -> preserved connection works again immediately!
            settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, false, 100, "7d", List.of()),
                    OAuthSettingService.shown(settings.readStored()), CEILING, OWNER, () -> { });
            endpointPolicy.invalidateCache();
            assertThat(mcpInitializeStatus(http, afterRefresh.accessToken())).isEqualTo(200);
            // DCR narrowed off via DB -> 404 on /oauth/register and omitted from discovery metadata
            assertThat(http.postText("/oauth/register", dcrBody).status()).isEqualTo(404);
            Reply metaDcrOff = http.get("/.well-known/oauth-authorization-server");
            assertThat(metaDcrOff.status()).isEqualTo(200);
            assertThat(metaDcrOff.body()).doesNotContain("registration_endpoint");
        } finally {
            putTheSettingsBack();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0690")
    @Test
    @DisplayName("OAS-13: a dynamic registration over the limit of live clients is answered 503 with the OAuth error temporarily_unavailable and no-store")
    void registrationOverTheLimitIsRefused(RawHttp http) {
        String registration = "{\"client_name\":\"Limit\",\"redirect_uris\":[\"" + REDIRECT + "\"]}";
        try {
            registered(http.postText("/oauth/register", registration));
            int live = (int) admin.listClients().stream()
                    .filter(client -> client.isLive() && client.registrationKind() == OAuthRegistrationKind.DCR).count();
            settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, true, live + 1, "7d", List.of()),
                    OAuthSettingService.shown(settings.readStored()), CEILING, OWNER, () -> { });
            endpointPolicy.invalidateCache();
            registered(http.postText("/oauth/register", registration));

            Reply refused = http.postText("/oauth/register", registration);

            assertThat(refused.status()).isEqualTo(503);
            assertThat(refused.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");
            assertThat(refused.header("Cache-Control")).hasValueSatisfying(value -> assertThat(value).contains("no-store"));
            assertThat(refused.header("WWW-Authenticate")).isEmpty();
        } finally {
            putTheSettingsBack();
        }
    }

    private void putTheSettingsBack() {
        settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, List.of()),
                OAuthSettingService.shown(settings.readStored()), CEILING, OWNER, () -> { });
        endpointPolicy.invalidateCache();
    }

    private String approveAndComplete(String clientId, String challenge, String author) {
        AuthorizeQuery query = new AuthorizeQuery(clientId, REDIRECT, "code", "st1", challenge, "S256",
                RESOURCE, null, RESOURCE);
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(query, author, List.of(), null), OWNER);
        String location = consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri();
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : URI.create(location).getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            params.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return params.get("code");
    }

    private Reply postForm(String path, Map<String, String> fields) throws Exception {
        StringBuilder form = new StringBuilder();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (!form.isEmpty()) {
                form.append('&');
            }
            form.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        TestHttp.Request req = TestHttp.Request.of("POST", URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .body(form.toString());
        try (TestHttp client = new TestHttp(Duration.ofSeconds(30))) {
            TestHttp.Reply resp = client.send(req);
            return new Reply(resp.status(), resp.headers(), resp.text());
        }
    }

    private static int mcpInitializeStatus(RawHttp http, String bearer) {
        return http.initializeOnly(Header.bearer(bearer)).status();
    }
}
