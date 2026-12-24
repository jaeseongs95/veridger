// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.support.BrowserHttp;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.SharedResources;

/**
 * The browser rules of the OAuth endpoints when no origin is configured: as on {@code /mcp}, no page of another origin
 * gets any CORS grant, and any request that carries an Origin header is refused before an endpoint runs. A client that
 * is not a browser (no Origin) is served.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=mcp-oauth-no-origin",
    "ledger.mcp.oauth.enabled=true",
    "ledger.mcp.oauth.dcr-enabled=true",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize"
})
@ResourceLock(SharedResources.SERVER_START)
class OAuthEndpointNoOriginTest {

    private static final String ANY_ORIGIN = "https://page.example";
    private static final String REGISTRATION = "{\"client_name\":\"Browser Client\","
            + "\"redirect_uris\":[\"http://127.0.0.1:51234/oauth/callback\"]}";

    @TempDir
    static Path oauthKeyDir;

    @DynamicPropertySource
    static void oauthKeyDirectoryAndNoOrigin(DynamicPropertyRegistry registry) {
        registry.add("ledger.mcp.oauth.key-directory", () -> oauthKeyDir.resolve("keys").toString());
        registry.add("ledger.mcp.allowed-origins", () -> "");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private OAuthAdminService admin;

    @Autowired
    private LedgerMcpProperties properties;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0556")
    @Test
    @DisplayName("OAS-05: with no allowed origin configured, no OAuth endpoint grants CORS to any origin, and a registration, token or discovery request that carries an Origin is refused with 403 without registering anything")
    void noOriginMeansNoCrossOriginAccess() {
        assertThat(properties.allowedOrigins()).isEmpty();
        BrowserHttp http = new BrowserHttp(port);
        int clientsBefore = admin.listClients().size();

        for (String path : new String[] {"/oauth/register", "/oauth/token", "/oauth/revoke", "/mcp"}) {
            Reply preflight = http.preflight(path, ANY_ORIGIN);
            assertThat(preflight.header("Access-Control-Allow-Origin")).as(path).isEmpty();
            assertThat(preflight.header("Access-Control-Allow-Methods")).as(path).isEmpty();
        }
        Reply mcpPreflight = http.preflight("/mcp", ANY_ORIGIN, "POST", "Authorization, Content-Type");
        assertThat(mcpPreflight.status()).isIn(401, 403);
        assertThat(mcpPreflight.header("Access-Control-Allow-Origin")).isEmpty();
        assertThat(mcpPreflight.header("Access-Control-Expose-Headers")).isEmpty();
        Reply registration = http.post("/oauth/register", "application/json", REGISTRATION, Header.origin(ANY_ORIGIN));
        assertThat(registration.status()).isEqualTo(403);
        assertThat(registration.header("Access-Control-Allow-Origin")).isEmpty();
        Reply simpleRegistration = http.post("/oauth/register", "text/plain", REGISTRATION, Header.origin(ANY_ORIGIN));
        assertThat(simpleRegistration.status()).isEqualTo(403);
        Reply token = http.post("/oauth/token", "application/x-www-form-urlencoded",
                "grant_type=refresh_token&refresh_token=x", Header.origin(ANY_ORIGIN));
        assertThat(token.status()).isEqualTo(403);
        Reply discovery = http.get("/.well-known/oauth-authorization-server", Header.origin(ANY_ORIGIN));
        assertThat(discovery.status()).isEqualTo(403);
        assertThat(discovery.header("Access-Control-Allow-Origin")).isEmpty();
        assertThat(admin.listClients()).hasSize(clientsBefore);

        Reply nonBrowser = http.post("/oauth/register", "application/json", REGISTRATION);
        assertThat(nonBrowser.status()).isEqualTo(201);
        assertThat(nonBrowser.header("Access-Control-Allow-Origin")).isEmpty();
        assertThat(admin.listClients()).hasSize(clientsBefore + 1);
    }
}
