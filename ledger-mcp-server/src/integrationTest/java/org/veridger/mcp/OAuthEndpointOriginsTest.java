// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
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
import org.veridger.mcp.support.BrowserHttp;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.SharedResources;

/**
 * The browser rules of the OAuth endpoints when an origin is configured ({@code ledger.mcp.allowed-origins}, the setting
 * of {@code /mcp}): only that origin is granted CORS and may send a request with an Origin header, a request without an
 * Origin (a client that is not a browser) passes whatever cookie it carries, and no answer makes a session.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=mcp-oauth-origins",
    "ledger.mcp.oauth.enabled=true",
    "ledger.mcp.oauth.dcr-enabled=true",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize"
})
@ResourceLock(SharedResources.SERVER_START)
class OAuthEndpointOriginsTest {

    private static final String OTHER_ORIGIN = "https://other.example";
    private static final String REGISTRATION = "{\"client_name\":\"Browser Client\","
            + "\"redirect_uris\":[\"http://127.0.0.1:51234/oauth/callback\"]}";
    private static final String JSON = "application/json";
    private static final String FORM = "application/x-www-form-urlencoded";

    @TempDir
    static Path oauthKeyDir;

    @DynamicPropertySource
    static void registerOAuthKeyDirectory(DynamicPropertyRegistry registry) {
        registry.add("ledger.mcp.oauth.key-directory", () -> oauthKeyDir.resolve("keys").toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private OAuthAdminService admin;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0896")
    @Test
    @DisplayName("OAS-03: with an allowed origin configured, a preflight and a request from it are granted CORS for that origin only, and one from another origin is refused with 403 before registering anything")
    void onlyTheConfiguredOriginIsGrantedCors() {
        BrowserHttp http = new BrowserHttp(port);
        int clientsBefore = admin.listClients().size();

        Reply allowedPreflight = http.preflight("/oauth/register", McpTestSettings.ALLOWED_ORIGIN);
        assertThat(allowedPreflight.status()).isEqualTo(200);
        assertThat(allowedPreflight.header("Access-Control-Allow-Origin")).contains(McpTestSettings.ALLOWED_ORIGIN);
        assertThat(allowedPreflight.header("Access-Control-Allow-Credentials")).isEmpty();

        Reply otherPreflight = http.preflight("/oauth/register", OTHER_ORIGIN);
        assertThat(otherPreflight.status()).isEqualTo(403);
        assertThat(otherPreflight.header("Access-Control-Allow-Origin")).isEmpty();

        Reply otherRegistration = http.post("/oauth/register", JSON, REGISTRATION, Header.origin(OTHER_ORIGIN));
        assertThat(otherRegistration.status()).isEqualTo(403);
        assertThat(otherRegistration.header("Access-Control-Allow-Origin")).isEmpty();
        Reply otherToken = http.post("/oauth/token", FORM, "grant_type=refresh_token&refresh_token=x",
                Header.origin(OTHER_ORIGIN));
        assertThat(otherToken.status()).isEqualTo(403);
        Reply otherDiscovery = http.get("/.well-known/oauth-authorization-server", Header.origin(OTHER_ORIGIN));
        assertThat(otherDiscovery.status()).isEqualTo(403);
        assertThat(admin.listClients()).hasSize(clientsBefore);

        Reply allowedRegistration = http.post("/oauth/register", JSON, REGISTRATION,
                Header.origin(McpTestSettings.ALLOWED_ORIGIN));
        assertThat(allowedRegistration.status()).isEqualTo(201);
        assertThat(allowedRegistration.header("Access-Control-Allow-Origin")).contains(McpTestSettings.ALLOWED_ORIGIN);
        assertThat(admin.listClients()).hasSize(clientsBefore + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0897")
    @Test
    @DisplayName("/mcp accepts CORS preflight from allowed origins with MCP headers, exposes Mcp-Session-Id on POST /mcp, and rejects disallowed origins")
    void mcpEndpointAppliesConfiguredCorsAndExposesSessionId(RawHttp rawHttp) {
        BrowserHttp browser = new BrowserHttp(port);

        Reply allowedPreflight = browser.preflight("/mcp", McpTestSettings.ALLOWED_ORIGIN,
                "POST", "Authorization, Content-Type, Accept, MCP-Protocol-Version, Mcp-Session-Id, Last-Event-ID");
        assertThat(allowedPreflight.status()).isEqualTo(200);
        assertThat(allowedPreflight.header("Access-Control-Allow-Origin")).contains(McpTestSettings.ALLOWED_ORIGIN);
        assertThat(allowedPreflight.header("Access-Control-Allow-Methods")).hasValueSatisfying(
                m -> assertThat(m).contains("GET").contains("POST").contains("DELETE").contains("OPTIONS"));
        assertThat(allowedPreflight.header("Access-Control-Allow-Headers")).hasValueSatisfying(
                h -> assertThat(h).containsIgnoringCase("Authorization")
                        .containsIgnoringCase("MCP-Protocol-Version")
                        .containsIgnoringCase("Mcp-Session-Id")
                        .containsIgnoringCase("Last-Event-ID"));
        assertThat(allowedPreflight.header("Access-Control-Allow-Credentials")).isEmpty();

        Reply disallowedPreflight = browser.preflight("/mcp", OTHER_ORIGIN, "POST", "Authorization, Content-Type");
        assertThat(disallowedPreflight.status()).isEqualTo(403);
        assertThat(disallowedPreflight.header("Access-Control-Allow-Origin")).isEmpty();

        Reply allowedInit = rawHttp.initialize(Header.bearer(McpTestSettings.TOKEN),
                Header.origin(McpTestSettings.ALLOWED_ORIGIN));
        assertThat(allowedInit.status()).isEqualTo(200);
        assertThat(allowedInit.header("Access-Control-Allow-Origin")).contains(McpTestSettings.ALLOWED_ORIGIN);
        assertThat(allowedInit.header("Access-Control-Expose-Headers")).hasValueSatisfying(
                h -> assertThat(h).containsIgnoringCase("Mcp-Session-Id"));
        allowedInit.header("Mcp-Session-Id").ifPresent(
                sid -> rawHttp.delete("/mcp", Header.bearer(McpTestSettings.TOKEN), Header.session(sid)));

        Reply disallowedPost = rawHttp.initialize(Header.bearer(McpTestSettings.TOKEN), Header.origin(OTHER_ORIGIN));
        assertThat(disallowedPost.status()).isEqualTo(403);
        assertThat(disallowedPost.header("Access-Control-Allow-Origin")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0898")
    @Test
    @DisplayName("OAS-04: a token, revocation or registration request without an Origin reaches the endpoint with or without a cookie, and no answer of the OAuth endpoints sets a cookie")
    void requestsWithoutAnOriginReachTheEndpointsStatelessly() {
        BrowserHttp http = new BrowserHttp(port);
        Header cookie = new Header("Cookie", "JSESSIONID=0123456789ABCDEF; AWSALB=sticky");

        for (Header[] headers : List.of(new Header[0], new Header[] {cookie})) {
            // the endpoints answer with their own OAuth error: the request passed the CSRF filter and the origin rule
            Reply token = http.post("/oauth/token", FORM, "grant_type=refresh_token&refresh_token=unknown", headers);
            assertThat(token.status()).isIn(400, 401);
            assertThat(token.body()).startsWith("{\"error\":");
            Reply revoke = http.post("/oauth/revoke", FORM, "token=unknown&client_id=oc_unknown", headers);
            assertThat(revoke.status()).isIn(200, 400, 401);
            assertThat(revoke.body()).doesNotContain("Forbidden");
            Reply register = http.post("/oauth/register", JSON, REGISTRATION, headers);
            assertThat(register.status()).isEqualTo(201);
            Reply discovery = http.get("/.well-known/oauth-authorization-server", headers);
            assertThat(discovery.status()).isEqualTo(200);
            assertThat(discovery.header("Access-Control-Allow-Origin")).isEmpty();
            for (Reply reply : List.of(token, revoke, register, discovery)) {
                assertThat(reply.header("Set-Cookie")).isEmpty();
            }
        }
    }
}
