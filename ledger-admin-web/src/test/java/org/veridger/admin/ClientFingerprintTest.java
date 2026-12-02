// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.veridger.admin.console.ApiController;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.ClientFingerprint;
import org.veridger.admin.session.RestoredOwnerAuthentication;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Unit tests for coarse {@link ClientFingerprint} classification and hardened {@link AdminSessionCookies} attributes.
 */
class ClientFingerprintTest {

    @Test
    @DisplayName("Classifies major browsers and operating systems while tolerating minor version bumps and null/oversized UAs")
    void classifiesBrowsersAndOperatingSystemsConsistently() {
        assertThat(ClientFingerprint.classify(null)).isEqualTo("Other / Other");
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

    @Test
    @DisplayName("RestoredOwnerAuthentication preserves immutable authorities, sign-in method, and owner identity")
    void restoredOwnerAuthenticationPreservesIdentityAndImmutability() {
        RestoredOwnerAuthentication oidc = new RestoredOwnerAuthentication(
                OwnerIdentity.of("oidc:https://idp.example#sub-1"), "  ", "oidc");
        assertThat(oidc.ownerIdentity()).isEqualTo(OwnerIdentity.of("oidc:https://idp.example#sub-1"));
        assertThat(oidc.signIn()).isEqualTo(ApiController.SignIn.OIDC);
        assertThat(oidc.getName()).isEqualTo("owner");
        assertThat(oidc.getPrincipal()).isEqualTo("owner");
        assertThat(oidc.getCredentials()).isNull();
        assertThat(oidc.getDetails()).isNull();
        assertThat(oidc.isAuthenticated()).isTrue();
        oidc.setAuthenticated(false);
        assertThatThrownBy(() -> oidc.setAuthenticated(true)).isInstanceOf(IllegalArgumentException.class);

        RestoredOwnerAuthentication token = new RestoredOwnerAuthentication(
                OwnerIdentity.of("token:owner"), "alice", "TOKEN");
        assertThat(token.signIn()).isEqualTo(ApiController.SignIn.TOKEN);
        assertThat(token.getName()).isEqualTo("alice");

        RestoredOwnerAuthentication fallback = new RestoredOwnerAuthentication(
                OwnerIdentity.of("passkey:owner"), null, null);
        assertThat(fallback.signIn()).isEqualTo(ApiController.SignIn.PASSKEY);
        assertThat(fallback.getName()).isEqualTo("owner");
    }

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
}
