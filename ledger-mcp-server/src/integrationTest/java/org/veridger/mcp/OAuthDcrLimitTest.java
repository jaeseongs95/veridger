// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.SharedResources;

/**
 * The limit of live dynamically registered clients on the endpoint: the context has a schema of its own and no other test
 * registers in it, so the limit of 2 is reached by the second registration of this test.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=mcp-oauth-dcr-limit",
    "ledger.mcp.oauth.enabled=true",
    "ledger.mcp.oauth.dcr-enabled=true",
    "ledger.mcp.oauth.dcr-max-clients=2",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize"
})
@ResourceLock(SharedResources.SERVER_START)
class OAuthDcrLimitTest {

    private static final String REGISTRATION = "{\"client_name\":\"Limit\","
            + "\"redirect_uris\":[\"http://127.0.0.1:51234/oauth/callback\"]}";

    @TempDir
    static Path oauthKeyDir;

    @DynamicPropertySource
    static void registerOAuthKeyDirectory(DynamicPropertyRegistry registry) {
        registry.add("ledger.mcp.oauth.key-directory", () -> oauthKeyDir.resolve("keys").toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0690")
    @Test
    @DisplayName("OAS-13: with dcr-max-clients=2, the third dynamic registration is answered 503 with the OAuth error temporarily_unavailable and no-store")
    void registrationOverTheLimitIsRefused(RawHttp http) {
        assertThat(http.postText("/oauth/register", REGISTRATION).status()).isEqualTo(201);
        assertThat(http.postText("/oauth/register", REGISTRATION).status()).isEqualTo(201);

        Reply refused = http.postText("/oauth/register", REGISTRATION);
        assertThat(refused.status()).isEqualTo(503);
        assertThat(refused.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");
        assertThat(refused.header("Cache-Control")).hasValueSatisfying(value -> assertThat(value).contains("no-store"));
        assertThat(refused.header("WWW-Authenticate")).isEmpty();
    }
}
