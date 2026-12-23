// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.app.Ui;
import org.veridger.admin.console.OAuthUiProperties;

@VeridgerKind("UNIT")
class ViewModeServiceTest {

    private static ViewModeService service(@Nullable Boolean secureCookie) {
        ServerProperties props = new ServerProperties();
        props.getServlet().getSession().getCookie().setSecure(secureCookie);
        return new ViewModeService(props);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5819")
    @Test
    @DisplayName("ViewModeService prioritizes cookie override over Sec-CH-UA-Mobile and User-Agent mobile tokens")
    void resolvesPriorityOrder() {
        ViewModeService svc = service(Boolean.TRUE);

        MockHttpServletRequest desktopUa = new MockHttpServletRequest("GET", "/issues");
        desktopUa.addHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 Chrome/131.0.0.0 Safari/537.36");
        assertThat(svc.resolve(desktopUa)).isEqualTo(new ViewModeService.Resolution(ViewMode.DESKTOP, false));

        MockHttpServletRequest mobileUa = new MockHttpServletRequest("GET", "/issues");
        mobileUa.addHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile/15E148");
        assertThat(svc.resolve(mobileUa)).isEqualTo(new ViewModeService.Resolution(ViewMode.MOBILE, false));

        MockHttpServletRequest chMobile = new MockHttpServletRequest("GET", "/issues");
        chMobile.addHeader("Sec-CH-UA-Mobile", "?1");
        chMobile.addHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 DesktopBrowser");
        assertThat(svc.resolve(chMobile)).isEqualTo(new ViewModeService.Resolution(ViewMode.MOBILE, false));

        MockHttpServletRequest chDesktopOverridesUa = new MockHttpServletRequest("GET", "/issues");
        chDesktopOverridesUa.addHeader("Sec-CH-UA-Mobile", "?0");
        chDesktopOverridesUa.addHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 Mobile");
        assertThat(svc.resolve(chDesktopOverridesUa)).isEqualTo(new ViewModeService.Resolution(ViewMode.DESKTOP, false));

        MockHttpServletRequest cookieDesktopOverridesAll = new MockHttpServletRequest("GET", "/issues");
        cookieDesktopOverridesAll.addHeader("Sec-CH-UA-Mobile", "?1");
        cookieDesktopOverridesAll.setCookies(new Cookie("OTHER", "1"), new Cookie(ViewModeService.COOKIE_NAME, "desktop"));
        assertThat(svc.resolve(cookieDesktopOverridesAll))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.DESKTOP, true));

        MockHttpServletRequest cookieMobileOverridesAll = new MockHttpServletRequest("GET", "/issues");
        cookieMobileOverridesAll.addHeader("Sec-CH-UA-Mobile", "?0");
        cookieMobileOverridesAll.setCookies(new Cookie(ViewModeService.COOKIE_NAME, "mobile"));
        assertThat(svc.resolve(cookieMobileOverridesAll))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.MOBILE, true));

        MockHttpServletRequest unknownCookieFallsBack = new MockHttpServletRequest("GET", "/issues");
        unknownCookieFallsBack.setCookies(new Cookie(ViewModeService.COOKIE_NAME, "tablet"));
        unknownCookieFallsBack.addHeader("Sec-CH-UA-Mobile", "?1");
        assertThat(svc.resolve(unknownCookieFallsBack)).isEqualTo(new ViewModeService.Resolution(ViewMode.MOBILE, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5820")
    @Test
    @DisplayName("applyPreference writes hardened cookies, clears on auto, and blocks open-redirect returnTo values")
    void writesCookiesAndSanitizesReturnTo() {
        ViewModeService svc = service(Boolean.FALSE);

        MockHttpServletResponse resMobile = new MockHttpServletResponse();
        assertThat(svc.applyPreference("mobile", "/issues?project=DEMO", resMobile))
                .isEqualTo("redirect:/issues?project=DEMO");
        assertThat(resMobile.getHeader(HttpHeaders.SET_COOKIE))
                .contains("LEDGER_ADMIN_VIEW=mobile")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/");

        MockHttpServletResponse resAuto = new MockHttpServletResponse();
        assertThat(svc.applyPreference("auto", "//evil.example/phish", resAuto)).isEqualTo("redirect:/");
        assertThat(resAuto.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");

        assertThat(ViewModeService.sanitizeReturnTo(null)).isEqualTo("/");
        assertThat(ViewModeService.sanitizeReturnTo("")).isEqualTo("/");
        assertThat(ViewModeService.sanitizeReturnTo("https://evil.example")).isEqualTo("/");
        assertThat(ViewModeService.sanitizeReturnTo("/ok\\bad")).isEqualTo("/");
        assertThat(ViewModeService.sanitizeReturnTo("/ok#frag")).isEqualTo("/");
        assertThat(ViewModeService.sanitizeReturnTo("/ok\r\nSet-Cookie: x=1")).isEqualTo("/");
        assertThat(ViewModeService.sanitizeReturnTo("/" + "a".repeat(2049))).isEqualTo("/");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5821")
    @Test
    @DisplayName("ViewModeInterceptor sets request attributes and Vary header; Ui reads resolved view mode and return path")
    void interceptorAndUiIntegration() {
        ViewModeService svc = service(null);
        ViewModeInterceptor interceptor = new ViewModeInterceptor(svc);
        Ui ui = new Ui(AdminMode.CONSOLE, new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY),
                new OAuthUiProperties(false, "http://127.0.0.1:8765/mcp"), svc);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/verifications");
        req.setQueryString("project=P1&show=PASS");
        req.addHeader("Sec-CH-UA-Mobile", "?1");
        MockHttpServletResponse res = new MockHttpServletResponse();

        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
            assertThat(ui.mobileView()).isTrue();
            assertThat(ui.desktopView()).isFalse();
            assertThat(ui.viewMode()).isEqualTo("mobile");
            assertThat(ui.viewModeOverridden()).isFalse();
            assertThat(ui.currentReturnPath()).isEqualTo("/verifications?project=P1&show=PASS");

            assertThat(interceptor.preHandle(req, res, new Object())).isTrue();
            assertThat(res.getHeader(HttpHeaders.VARY)).contains("User-Agent").contains("Sec-CH-UA-Mobile");
            assertThat(ui.mobileView()).isTrue();
            assertThat(ui.viewMode()).isEqualTo("mobile");
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
        assertThat(ui.desktopView()).isTrue();
        assertThat(ui.currentReturnPath()).isEqualTo("/");
    }
}
