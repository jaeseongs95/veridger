// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.security.web.SecurityFilterChain;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.config.OAuthKeyStartConfiguration;
import org.veridger.mcp.config.OAuthPruneSchedule;
import org.veridger.mcp.oauth.OAuthDiscoveryController;
import org.veridger.mcp.oauth.OAuthEndpointsSecurityConfiguration;
import org.veridger.mcp.oauth.OAuthRegistrationController;
import org.veridger.mcp.oauth.OAuthTokenController;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;

/**
 * A default installation does not turn OAuth on ({@code ledger.mcp.oauth.enabled} is not set): the MCP server must then
 * answer exactly as the release before OAuth did (the expected values were measured on that release with this test),
 * except that no answer sets a session cookie anymore ({@link #RELEASED_401_HEADER_NAMES}). The
 * 401 challenge of {@code /mcp} is the one of Spring Security's bearer entry point with its own default
 * {@code resource_metadata} (the origin of the request). No OAuth bean of the server is in the context. None of the
 * OAuth paths of the server answers, not even to a caller with the bearer token. The protected resource document is the
 * one that Spring Security's resource server serves by itself, as it did in that release.
 */
@VeridgerKind("INT")
@McpServerTest
class OAuthDisabledDefaultInstallTest {

    /**
     * The names of the headers of a 401 answer of {@code /mcp} in the release before OAuth, without {@code Date} and
     * {@code Content-Length}. A POST without a token gets the same ones now. In that release its 401 also set a session
     * cookie: the CSRF filter of the chain, which answers such a POST (the refusal is turned into the bearer challenge),
     * kept its token in a new HTTP session. The chain keeps no session, so that cookie is the one difference allowed.
     */
    private static final List<String> RELEASED_401_HEADER_NAMES = List.of("cache-control", "expires", "pragma",
            "www-authenticate", "x-content-type-options", "x-frame-options", "x-xss-protection");

    /**
     * Same headers for {@code /mcp} when {@code ledger.mcp.allowed-origins} is configured (as in {@link McpServerTest}):
     * Spring's CORS filter adds {@code Vary} on the CORS-enabled MCP endpoint.
     */
    private static final List<String> RELEASED_401_MCP_HEADER_NAMES = List.of("cache-control", "expires", "pragma",
            "vary", "www-authenticate", "x-content-type-options", "x-frame-options", "x-xss-protection");

    @LocalServerPort
    private int port;

    @Autowired
    private ApplicationContext context;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1036")
    @Test
    @DisplayName("OAS-01: with OAuth off, the 401 of /mcp without a token or with a wrong one carries the released challenge and headers, without the session cookie that the release set on a POST without a token")
    void unauthenticatedMcpAnswersWithTheReleasedChallenge(RawHttp http) {
        Reply missing = http.callToolWithoutSession("ledger_projects", new Calls.Nothing());
        Reply wrong = http.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                Header.bearer("not-the-token-0123456789"));
        Reply probe = http.get("/mcp");

        assertReleasedChallenge(missing, RELEASED_401_MCP_HEADER_NAMES);
        assertReleasedChallenge(wrong, RELEASED_401_MCP_HEADER_NAMES);
        assertReleasedChallenge(probe, RELEASED_401_MCP_HEADER_NAMES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1035")
    @Test
    @DisplayName("OAS-02: with OAuth off, no OAuth bean is in the context and no OAuth path answers, even with the bearer token")
    void noOAuthBeanAndNoOAuthEndpoint(RawHttp http) {
        for (Class<?> type : List.of(OAuthEndpointsSecurityConfiguration.class, OAuthRegistrationController.class,
                OAuthTokenController.class, OAuthDiscoveryController.class, OAuthKeyStartConfiguration.class,
                OAuthPruneSchedule.class)) {
            assertThat(context.getBeanNamesForType(type)).as(type.getSimpleName()).isEmpty();
        }
        Map<String, SecurityFilterChain> chains = context.getBeansOfType(SecurityFilterChain.class);
        assertThat(chains).doesNotContainKey("oauthEndpointsSecurity");

        Header token = Header.bearer(McpTestSettings.TOKEN);
        String releasedDocument = "{\"resource\":\"http://127.0.0.1:" + port + "\",\"bearer_methods_supported\":"
                + "[\"header\"],\"tls_client_certificate_bound_access_tokens\":true}";
        for (Reply document : List.of(http.get("/.well-known/oauth-protected-resource", token),
                http.get("/.well-known/oauth-protected-resource"))) {
            assertThat(document.status()).isEqualTo(200);
            assertThat(document.body()).isEqualTo(releasedDocument);
        }
        for (String path : List.of("/.well-known/oauth-authorization-server", "/.well-known/jwks.json")) {
            assertThat(http.get(path, token).status()).as(path).isEqualTo(404);
            assertReleasedChallenge(http.get(path), RELEASED_401_HEADER_NAMES);
        }
        for (String path : List.of("/oauth/register", "/oauth/token", "/oauth/revoke")) {
            assertThat(http.postText(path, "{}", token).status()).as(path).isEqualTo(404);
            assertReleasedChallenge(http.postText(path, "{}"), RELEASED_401_HEADER_NAMES);
        }
    }

    private void assertReleasedChallenge(Reply reply, List<String> headerNames) {
        assertThat(reply.status()).isEqualTo(401);
        assertThat(reply.headers().allValues("WWW-Authenticate")).containsExactly(
                "Bearer resource_metadata=\"http://127.0.0.1:" + port + "/.well-known/oauth-protected-resource\"");
        assertThat(headerNames(reply)).isEqualTo(headerNames);
        assertThat(reply.body()).isEmpty();
    }

    private static List<String> headerNames(Reply reply) {
        return reply.headers().map().keySet().stream()
                .map(name -> name.toLowerCase(Locale.ROOT))
                .filter(name -> !"date".equals(name) && !"content-length".equals(name) && !":status".equals(name))
                .sorted()
                .toList();
    }
}
