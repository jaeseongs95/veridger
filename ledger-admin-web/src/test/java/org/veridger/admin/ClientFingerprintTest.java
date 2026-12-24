// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.console.ApiController;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.session.AdminSessionContextRepository;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.AdminSessionFilter;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.admin.session.AdminSessionLogoutHandler;
import org.veridger.admin.session.ClientFingerprint;
import org.veridger.admin.session.RestoredOwnerAuthentication;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Unit tests for coarse {@link ClientFingerprint} classification and hardened {@link AdminSessionCookies} attributes.
 */
@VeridgerKind("UNIT")
class ClientFingerprintTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0167")
    @Test
    @DisplayName("Classifies major browsers and operating systems while tolerating minor version bumps and null/oversized UAs")
    void classifiesBrowsersAndOperatingSystemsConsistently() {
        assertThat(ClientFingerprint.classifyUserAgent(null)).isEqualTo("Other / Other");
        assertThat(ClientFingerprint.classifyUserAgent("   ")).isEqualTo("Other / Other");

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0 Safari/537.36");
        assertThat(ClientFingerprint.classify(req)).isEqualTo("Chrome / Windows");

        assertThat(ClientFingerprint.classifyUserAgent(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/132.0.0.0 Safari/537.36 Edg/132.0.0.0"))
                .isEqualTo("Edge / Windows");
        assertThat(ClientFingerprint.classifyUserAgent(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 Chrome/131.0.0.0 OPR/114.0.0.0"))
                .isEqualTo("Opera / macOS");
        assertThat(ClientFingerprint.classifyUserAgent(
                "Mozilla/5.0 (X11; Linux x86_64; rv:132.0) Gecko/20100101 Firefox/132.0"))
                .isEqualTo("Firefox / Linux");
        assertThat(ClientFingerprint.classifyUserAgent(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 FxiOS/132.0 Safari/605.1.15"))
                .isEqualTo("Firefox / iOS");
        assertThat(ClientFingerprint.classifyUserAgent(
                "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 CriOS/131.0.0.0 Mobile Safari/537.36"))
                .isEqualTo("Chrome / Android");
        assertThat(ClientFingerprint.classifyUserAgent(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/605.1.15 Version/18.0 Safari/605.1.15"))
                .isEqualTo("Safari / macOS");
        assertThat(ClientFingerprint.classifyUserAgent("Java-http-client/25.0.2")).isEqualTo("Java-HttpClient / Other");
        assertThat(ClientFingerprint.classifyUserAgent("curl/8.10.1")).isEqualTo("Curl / Other");
        assertThat(ClientFingerprint.classifyUserAgent("Opera/9.80 (Macintosh; Intel Mac OS X) Presto/2.12"))
                .isEqualTo("Opera / macOS");
        assertThat(ClientFingerprint.classifyUserAgent("Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X) Safari/605.1"))
                .isEqualTo("Safari / iOS");
        assertThat(ClientFingerprint.classifyUserAgent("Mozilla/5.0 (iPod touch; CPU iPhone OS 15_0) Chrome/100"))
                .isEqualTo("Chrome / iOS");
        assertThat(ClientFingerprint.classifyUserAgent("CustomClient/" + "x".repeat(700))).isEqualTo("Other / Other");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0164")
    @Test
    @DisplayName("RestoredOwnerAuthentication preserves immutable authorities, sign-in method, and owner identity")
    void restoredOwnerAuthenticationPreservesIdentityAndImmutability() {
        RestoredOwnerAuthentication oidc = new RestoredOwnerAuthentication(
                OwnerIdentity.of("oidc:https://idp.example#sub-1"), "  ", AdminSignInMethod.OIDC);
        assertThat(oidc.ownerIdentity()).isEqualTo(OwnerIdentity.of("oidc:https://idp.example#sub-1"));
        assertThat(oidc.signIn()).isEqualTo(ApiController.SignIn.OIDC);
        assertThat(oidc.getName()).isEqualTo("owner");
        assertThat(oidc.getPrincipal()).isEqualTo("owner");
        assertThat(oidc.getCredentials()).isNull();
        assertThat(oidc.getDetails()).isNull();
        assertThat(oidc.isAuthenticated()).isTrue();
        oidc.setAuthenticated(false);
        assertThatThrownBy(() -> authenticateAgain(oidc)).isInstanceOf(IllegalArgumentException.class);

        RestoredOwnerAuthentication token = new RestoredOwnerAuthentication(
                OwnerIdentity.of("token:owner"), "alice", AdminSignInMethod.TOKEN);
        assertThat(token.signIn()).isEqualTo(ApiController.SignIn.TOKEN);
        assertThat(token.getName()).isEqualTo("alice");

        RestoredOwnerAuthentication passkey = new RestoredOwnerAuthentication(
                OwnerIdentity.of("passkey:owner"), "bob", AdminSignInMethod.PASSKEY);
        assertThat(passkey.signIn()).isEqualTo(ApiController.SignIn.PASSKEY);
        assertThat(passkey.getName()).isEqualTo("bob");

        RestoredOwnerAuthentication fallback = new RestoredOwnerAuthentication(
                OwnerIdentity.of("passkey:owner"), null, null);
        assertThat(fallback.signIn()).isEqualTo(ApiController.SignIn.PASSKEY);
        assertThat(fallback.getName()).isEqualTo("owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0166")
    @Test
    @DisplayName("Cookies default to Secure=true, HttpOnly, SameSite=Strict, Path=/ and clear cleanly")
    void cookiesDefaultToHardenedAttributes() {
        ServerProperties defaults = new ServerProperties();
        AdminSessionCookies cookies = new AdminSessionCookies(defaults);

        MockHttpServletResponse response = new MockHttpServletResponse();
        cookies.writeAuthCookie(response, "tok-123", 0L);
        cookies.clearAuthCookie(response);
        cookies.clearSessionCookie(response);

        List<String> setCookies = response.getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(setCookies).hasSize(3);
        assertThat(setCookies.get(0)).contains("LEDGER_ADMIN_AUTH=tok-123").contains("HttpOnly")
                .contains("Secure").contains("SameSite=Strict").contains("Path=/").contains("Max-Age=1");
        assertThat(setCookies.get(1)).contains("LEDGER_ADMIN_AUTH=").contains("Max-Age=0").contains("HttpOnly")
                .contains("Secure").contains("SameSite=Strict");
        assertThat(setCookies.get(2)).contains("LEDGER_ADMIN_SESSION=").contains("Max-Age=0").contains("HttpOnly")
                .contains("Secure").contains("SameSite=Strict");

        ServerProperties custom = new ServerProperties();
        custom.getServlet().getSession().getCookie().setSecure(Boolean.FALSE);
        custom.getServlet().getSession().getCookie().setName("CUSTOM_SESS");
        AdminSessionCookies insecure = new AdminSessionCookies(custom);
        MockHttpServletRequest noCookies = new MockHttpServletRequest();
        assertThat(insecure.extractRawToken(noCookies)).isNull();
        MockHttpServletRequest withOtherAndTarget = new MockHttpServletRequest();
        withOtherAndTarget.setCookies(new Cookie("OTHER", "1"), new Cookie(AdminSessionCookies.COOKIE_NAME, "val-999"));
        assertThat(insecure.extractRawToken(withOtherAndTarget)).isEqualTo("val-999");

        MockHttpServletResponse insecureResp = new MockHttpServletResponse();
        insecure.clearSessionCookie(insecureResp);
        assertThat(insecureResp.getHeader(HttpHeaders.SET_COOKIE)).startsWith("CUSTOM_SESS=")
                .doesNotContain("; Secure");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7298")
    @Test
    @DisplayName("a sign-in whose session family cannot be opened fails and leaves no signed-in session and no cookie")
    void aSignInWithoutAFamilyLeavesNoSignedInSession() {
        AdminSessionService service = mock(AdminSessionService.class);
        IllegalStateException refused = new IllegalStateException("no family");
        when(service.createSession(any(), any(), any(), any())).thenThrow(refused);
        var provider = new StaticListableBeanFactory(Map.of("sessions", service)).getBeanProvider(AdminSessionService.class);
        AdminSessionContextRepository repo = new AdminSessionContextRepository(provider, new OwnerActorResolver(),
                new AdminSessionCookies(new ServerProperties()),
                new SessionSignIn(SessionSignInTest.properties(SignInMethod.PASSKEY, null, null), provider));
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        var signedIn = new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("owner", null,
                List.of(new SimpleGrantedAuthority("ROLE_OWNER"))));

        assertThatThrownBy(() -> repo.saveContext(signedIn, request, response)).isSameAs(refused);

        assertThat(repo.containsContext(request)).isFalse();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0165")
    @Test
    @DisplayName("Filter, logout handler, and context repository enforce setup-mode and context-path isolation cleanly")
    void setupModeAndContextPathBoundariesHold() throws Exception {
        StaticListableBeanFactory emptyFactory = new StaticListableBeanFactory();
        var emptyProvider = emptyFactory.getBeanProvider(AdminSessionService.class);
        AdminSessionCookies cookies = new AdminSessionCookies(new ServerProperties());

        // Logout handler with unavailable service still clears auth cookie safely without throwing
        AdminSessionLogoutHandler logout = new AdminSessionLogoutHandler(emptyProvider, cookies);
        MockHttpServletResponse logoutResp = new MockHttpServletResponse();
        logout.logout(new MockHttpServletRequest(), logoutResp, null);
        assertThat(logoutResp.getHeader(HttpHeaders.SET_COOKIE)).contains("LEDGER_ADMIN_AUTH=").contains("Max-Age=0");

        // Context repository with unavailable service saves nothing persistent
        SessionSignIn signIn = new SessionSignIn(SessionSignInTest.properties(SignInMethod.PASSKEY, null, null),
                SessionSignInTest.sessions(() -> {
                    throw new AssertionError("a passkey sign-in asks for no salt");
                }));
        AdminSessionContextRepository repo = new AdminSessionContextRepository(emptyProvider, new OwnerActorResolver(),
                cookies, signIn);
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();
        repo.saveContext(new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("owner", null,
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")))), req, res);
        assertThat(res.getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(line -> line.contains(AdminSessionCookies.COOKIE_NAME));

        // OIDC principal shape checks (verify issuer#subject format compatibility)
        var oidcUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")),
                OidcIdToken.withTokenValue("id-tok").issuer("https://idp.example").subject("sub-42")
                        .claim("sub", "sub-42").build());
        var oidcAuth = new OAuth2AuthenticationToken(oidcUser, oidcUser.getAuthorities(), "oidc");
        assertThat(new OwnerActorResolver().of(oidcAuth).value()).isEqualTo("oidc:https://idp.example#sub-42");

        // Filter skips static/healthz/oauth2/POST-login paths even with a non-empty contextPath
        AdminSessionFilter filter = new AdminSessionFilter(emptyProvider, cookies, signIn);
        AtomicInteger chainCalls = new AtomicInteger();
        FilterChain chain = (_, _) -> chainCalls.incrementAndGet();
        for (String[] pair : new String[][] { { "GET", "/admin/healthz" }, { "GET", "/admin/favicon.ico" }, { "GET", "/admin/favicon.svg" },
                { "GET", "/admin/css/base.css" }, { "GET", "/admin/js/admin/main.js" },
                { "GET", "/admin/oauth2/authorization/idp" }, { "GET", "/admin/login/oauth2/code/idp" },
                { "POST", "/admin/login" } }) {
            MockHttpServletRequest assetReq = new MockHttpServletRequest(pair[0], pair[1]);
            assetReq.setContextPath("/admin");
            MockHttpServletResponse assetRes = new MockHttpServletResponse();
            filter.doFilter(assetReq, assetRes, chain);
            assertThat(assetRes.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        }
        assertThat(chainCalls.get()).isEqualTo(8);
    }

    /** What a caller of the framework does that marks a signed-in session as authenticated on its own. */
    private static void authenticateAgain(Authentication signedIn) {
        signedIn.setAuthenticated(true);
    }
}
