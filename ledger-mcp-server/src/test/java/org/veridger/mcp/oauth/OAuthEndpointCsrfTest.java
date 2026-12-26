// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.util.unit.DataSize;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.security.NoStoredCsrfTokens;
import org.veridger.mcp.security.TransportOriginAuthorization;
import org.veridger.mcp.support.TestMcpProperties;

/**
 * The CSRF and CORS parts of the OAuth endpoint chain, run with the filter of Spring Security itself: the CSRF filter stays
 * on, a POST passes it only with no Origin or the one allowed origin (cookies do not matter, as the chain reads none), it
 * keeps no token and makes no session; the CORS configuration is empty without a configured origin and never a wildcard.
 */
@VeridgerKind("UNIT")
class OAuthEndpointCsrfTest {

    private static final String ALLOWED = "http://localhost:3000";

    private record Outcome(int status, boolean passed) {
    }

    private static Outcome run(MockHttpServletRequest request) throws Exception {
        TransportOriginAuthorization origin = new TransportOriginAuthorization(TestMcpProperties.of(
                "secret-bearer-token-0123456789", List.of("127.0.0.1"), List.of(ALLOWED), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5)));
        CsrfFilter filter = new CsrfFilter(new NoStoredCsrfTokens());
        filter.setRequestHandler(OAuthEndpointCsrf.handler(origin::allows));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(request.getSession(false)).as("no session is made").isNull();
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).as("no cookie is set").isNull();
        return new Outcome(response.getStatus(), chain.getRequest() != null);
    }

    private static MockHttpServletRequest post(String... origins) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth/token");
        for (String value : origins) {
            request.addHeader(HttpHeaders.ORIGIN, value);
        }
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6733")
    @Test
    @DisplayName("OAS-06: the CSRF filter of the OAuth endpoints passes a POST without an Origin or with the allowed one, with or without a cookie, and answers a POST from another origin or with two Origin headers with 403")
    void csrfTokenIsBoundToTheOrigin() throws Exception {
        assertThat(run(post())).isEqualTo(new Outcome(200, true));
        assertThat(run(post("HTTP://LOCALHOST:3000"))).isEqualTo(new Outcome(200, true));
        MockHttpServletRequest withCookie = post();
        withCookie.setCookies(new Cookie("JSESSIONID", "0123456789ABCDEF"));
        assertThat(run(withCookie)).isEqualTo(new Outcome(200, true));

        assertThat(run(post("https://other.example"))).as("another origin").isEqualTo(new Outcome(403, false));
        assertThat(run(post(ALLOWED, ALLOWED))).as("two Origin headers").isEqualTo(new Outcome(403, false));
        assertThat(run(post("null"))).as("an opaque origin").isEqualTo(new Outcome(403, false));

        MockHttpServletRequest otherGet = new MockHttpServletRequest("GET", "/.well-known/jwks.json");
        otherGet.addHeader(HttpHeaders.ORIGIN, "https://other.example");
        assertThat(run(otherGet)).as("a safe method is not a CSRF case").isEqualTo(new Outcome(200, true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6734")
    @Test
    @DisplayName("OAS-07: the CORS configuration of the OAuth endpoints is absent without a configured origin, and otherwise names exactly the configured origins without credentials")
    void corsConfigurationNamesOnlyConfiguredOrigins() {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/oauth/register");

        CorsConfigurationSource none = OAuthEndpointsSecurityConfiguration.corsConfigurationSource(List.of());
        assertThat(none.getCorsConfiguration(request)).isNull();

        CorsConfigurationSource some = OAuthEndpointsSecurityConfiguration.corsConfigurationSource(
                List.of(ALLOWED, "https://app.example"));
        CorsConfiguration config = some.getCorsConfiguration(request);
        assertThat(config).isNotNull();
        assertThat(config.getAllowedOrigins()).containsExactly(ALLOWED, "https://app.example");
        assertThat(config.getAllowedOriginPatterns()).isNull();
        assertThat(config.getAllowCredentials()).isFalse();
        assertThat(config.checkOrigin("https://other.example")).isNull();
        assertThat(config.checkOrigin(ALLOWED)).isEqualTo(ALLOWED);
    }
}
