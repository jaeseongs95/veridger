// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

class CookieOAuth2AuthorizationRequestRepositoryTest {

    @Test
    @DisplayName("SameSite=Lax correlation cookie survives cross-site OIDC callback without session cookie and isolates concurrent login tabs")
    void sameSiteLaxCookieSupportsCrossSiteCallbackAndConcurrentTabs() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-16T12:00:00Z"), ZoneOffset.UTC);
        ServerProperties server = new ServerProperties();
        server.getServlet().getSession().getCookie().setSecure(true);
        CookieOAuth2AuthorizationRequestRepository repo = new CookieOAuth2AuthorizationRequestRepository(clock, server);

        OAuth2AuthorizationRequest req1 = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://idp.example/authorize")
                .clientId("client-1")
                .redirectUri("https://admin.example/login/oauth2/code/mock")
                .state("state-tab-1")
                .build();
        OAuth2AuthorizationRequest req2 = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://idp.example/authorize")
                .clientId("client-1")
                .redirectUri("https://admin.example/login/oauth2/code/mock")
                .state("state-tab-2")
                .build();

        MockHttpServletRequest start1 = new MockHttpServletRequest("GET", "/oauth2/authorization/mock");
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        repo.saveAuthorizationRequest(req1, start1, resp1);

        List<String> setCookies1 = resp1.getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(setCookies1).singleElement().satisfies(line -> {
            assertThat(line).startsWith(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME + "=");
            assertThat(line).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/login/oauth2/code");
        });
        String cookieVal = extractCookieValue(setCookies1.getFirst());

        // Second concurrent login tab reuses the browser correlation cookie without overwriting tab 1
        MockHttpServletRequest start2 = new MockHttpServletRequest("GET", "/oauth2/authorization/mock");
        start2.setCookies(new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, cookieVal));
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        repo.saveAuthorizationRequest(req2, start2, resp2);

        // Cross-site callback arrives WITHOUT HttpSession cookie (SameSite=Strict dropped), ONLY correlation cookie
        MockHttpServletRequest cb1 = new MockHttpServletRequest("GET", "/login/oauth2/code/mock");
        cb1.setParameter("state", "state-tab-1");
        cb1.setCookies(new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, cookieVal));
        MockHttpServletResponse cbResp1 = new MockHttpServletResponse();
        assertThat(repo.loadAuthorizationRequest(cb1)).isSameAs(req1);
        assertThat(repo.removeAuthorizationRequest(cb1, cbResp1)).isSameAs(req1);
        // Single-use: replay of state-tab-1 returns null
        assertThat(repo.loadAuthorizationRequest(cb1)).isNull();

        // Tab 2 is still intact and completes cleanly, then clears the cookie
        MockHttpServletRequest cb2 = new MockHttpServletRequest("GET", "/login/oauth2/code/mock");
        cb2.setParameter("state", "state-tab-2");
        cb2.setCookies(new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, cookieVal));
        MockHttpServletResponse cbResp2 = new MockHttpServletResponse();
        assertThat(repo.removeAuthorizationRequest(cb2, cbResp2)).isSameAs(req2);
        assertThat(cbResp2.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(line ->
                assertThat(line).contains("Max-Age=0", "SameSite=Lax"));
    }

    @Test
    @DisplayName("Repository handles null/blank state, null request save, expired entries, contextPath, non-secure cookie, and MAX_ENTRIES cap")
    void repositoryBoundaryPaths() {
        Instant[] now = { Instant.parse("2026-12-16T12:00:00Z") };
        Clock mutableClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0];
            }
        };
        ServerProperties server = new ServerProperties();
        server.getServlet().getSession().getCookie().setSecure(false);
        CookieOAuth2AuthorizationRequestRepository repo = new CookieOAuth2AuthorizationRequestRepository(mutableClock, server);

        // Missing or blank state returns null
        MockHttpServletRequest noState = new MockHttpServletRequest("GET", "/login/oauth2/code/mock");
        assertThat(repo.loadAuthorizationRequest(noState)).isNull();
        noState.setParameter("state", "   ");
        assertThat(repo.loadAuthorizationRequest(noState)).isNull();

        // Short/blank/unrelated cookies are ignored and a fresh token is minted with contextPath
        OAuth2AuthorizationRequest req = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://idp.example/authorize")
                .clientId("client-1")
                .redirectUri("https://admin.example/app/login/oauth2/code/mock")
                .state("state-short")
                .build();
        MockHttpServletRequest start = new MockHttpServletRequest("GET", "/app/oauth2/authorization/mock");
        start.setContextPath("/app");
        start.setSecure(true);
        start.setCookies(
                new Cookie("OTHER", "abc"),
                new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, "   "),
                new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, "too-short"));
        MockHttpServletResponse resp = new MockHttpServletResponse();
        repo.saveAuthorizationRequest(req, start, resp);
        String setCookie = resp.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).contains("Path=/app/login/oauth2/code", "Secure");
        String tok = extractCookieValue(setCookie);

        // Expired entry is not returned on load or remove
        now[0] = now[0].plusSeconds(600);
        MockHttpServletRequest expiredReq = new MockHttpServletRequest("GET", "/app/login/oauth2/code/mock");
        expiredReq.setContextPath("/app");
        expiredReq.setParameter("state", "state-short");
        expiredReq.setCookies(new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, tok));
        assertThat(repo.loadAuthorizationRequest(expiredReq)).isNull();
        assertThat(repo.removeAuthorizationRequest(expiredReq, new MockHttpServletResponse())).isNull();

        // saveAuthorizationRequest(null, ...) delegates to removeAuthorizationRequest
        MockHttpServletResponse nullSaveResp = new MockHttpServletResponse();
        repo.saveAuthorizationRequest(null, expiredReq, nullSaveResp);
        assertThat(nullSaveResp.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");

        // Filling beyond MAX_ENTRIES evicts oldest cleanly without throwing
        for (int i = 0; i < 1030; i++) {
            OAuth2AuthorizationRequest r = OAuth2AuthorizationRequest.authorizationCode()
                    .authorizationUri("https://idp.example/authorize")
                    .clientId("c")
                    .redirectUri("http://localhost/login/oauth2/code/mock")
                    .state("st-" + i)
                    .build();
            MockHttpServletRequest s = new MockHttpServletRequest("GET", "/oauth2/authorization/mock");
            s.setCookies(new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, tok));
            repo.saveAuthorizationRequest(r, s, new MockHttpServletResponse());
        }
        MockHttpServletRequest last = new MockHttpServletRequest("GET", "/login/oauth2/code/mock");
        last.setParameter("state", "st-1029");
        last.setCookies(new Cookie(CookieOAuth2AuthorizationRequestRepository.COOKIE_NAME, tok));
        assertThat(repo.loadAuthorizationRequest(last)).isNotNull();
    }

    private static String extractCookieValue(String setCookieHeader) {
        int eq = setCookieHeader.indexOf('=');
        int semi = setCookieHeader.indexOf(';', eq);
        return setCookieHeader.substring(eq + 1, semi);
    }
}
