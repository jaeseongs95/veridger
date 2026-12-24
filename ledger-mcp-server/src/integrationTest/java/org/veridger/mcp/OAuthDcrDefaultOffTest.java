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
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.SharedResources;

/**
 * Turning OAuth on does not turn dynamic client registration on: without {@code ledger.mcp.oauth.dcr-enabled} the
 * registration endpoint does not answer and the authorization server metadata does not name it.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=mcp-oauth-dcr-default",
    "ledger.mcp.oauth.enabled=true",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize"
})
@ResourceLock(SharedResources.SERVER_START)
class OAuthDcrDefaultOffTest {

    @TempDir
    static Path oauthKeyDir;

    @DynamicPropertySource
    static void registerOAuthKeyDirectory(DynamicPropertyRegistry registry) {
        registry.add("ledger.mcp.oauth.key-directory", () -> oauthKeyDir.resolve("keys").toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private LedgerMcpProperties properties;

    @Autowired
    private OAuthAdminService admin;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0991")
    @Test
    @DisplayName("OAS-12: with OAuth on and dynamic registration not set, registration is off: POST /oauth/register is 404 regardless of Content-Type or body syntax and registers nothing, and the authorization server metadata has no registration_endpoint")
    void dynamicRegistrationIsOffByDefault(RawHttp http) {
        assertThat(properties.oauth().dcrEnabled()).isFalse();
        assertThat(properties.oauth().dcrMaxClients())
                .isEqualTo(LedgerMcpProperties.OAuth.DEFAULT_DCR_MAX_CLIENTS).isEqualTo(100);
        int clientsBefore = admin.listClients().size();

        Reply registration = http.postText("/oauth/register",
                "{\"client_name\":\"Any\",\"redirect_uris\":[\"http://127.0.0.1:51234/oauth/callback\"]}");
        assertThat(registration.status()).isEqualTo(404);

        BrowserHttp browser = new BrowserHttp(port);
        assertThat(browser.post("/oauth/register", "application/json", "{bad").status()).isEqualTo(404);
        assertThat(browser.post("/oauth/register", "text/plain", "not json").status()).isEqualTo(404);
        assertThat(admin.listClients()).hasSize(clientsBefore);

        Reply metadata = http.get("/.well-known/oauth-authorization-server");
        assertThat(metadata.status()).isEqualTo(200);
        assertThat(metadata.body()).contains("\"token_endpoint\"").doesNotContain("registration_endpoint");
    }
}
