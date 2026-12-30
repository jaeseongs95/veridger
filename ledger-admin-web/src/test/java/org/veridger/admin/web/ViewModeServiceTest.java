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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class ViewModeServiceTest {

    private static ViewModeService service(@Nullable Boolean secureCookie) {
        ServerProperties props = new ServerProperties();
        props.getServlet().getSession().getCookie().setSecure(secureCookie);
        return new ViewModeService(props);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5819")
    @Test
    @DisplayName("the device a page is made for is the one the owner chose, else the tablet or phone that the headers name, "
            + "else a desktop")
    void resolvesPriorityOrder() {
        ViewModeService svc = service(Boolean.TRUE);

        MockHttpServletRequest desktopUa = new MockHttpServletRequest("GET", "/issues");
        desktopUa.addHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 Chrome/131.0.0.0 Safari/537.36");
        assertThat(svc.resolve(desktopUa)).isEqualTo(new ViewModeService.Resolution(ViewMode.DESKTOP, false));

        assertThat(svc.resolve(request("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile/15E148", null)))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.PHONE, false));
        assertThat(svc.resolve(request("Mozilla/5.0 DesktopBrowser", "?1")))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.PHONE, false));
        assertThat(svc.resolve(request("Mozilla/5.0 Mobile", "?0")))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.PHONE, false));
        assertThat(svc.resolve(request("Mozilla/5.0 (iPad; CPU OS 18_0) Mobile/15E148", null)))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.TABLET, false));
        assertThat(svc.resolve(request("Mozilla/5.0 (Linux; Android 15; SM-X810) Chrome/131.0.0.0 Safari/537.36", "?0")))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.TABLET, false));

        MockHttpServletRequest cookieDesktopOverridesAll = request("Mozilla/5.0 Mobile", "?1");
        cookieDesktopOverridesAll.setCookies(new Cookie("OTHER", "1"), new Cookie(ViewModeService.COOKIE_NAME, "desktop"));
        assertThat(svc.resolve(cookieDesktopOverridesAll))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.DESKTOP, true));

        MockHttpServletRequest cookiePhoneOverridesAll = request("Mozilla/5.0 Chrome/131.0.0.0", "?0");
        cookiePhoneOverridesAll.setCookies(new Cookie(ViewModeService.COOKIE_NAME, "phone"));
        assertThat(svc.resolve(cookiePhoneOverridesAll))
                .isEqualTo(new ViewModeService.Resolution(ViewMode.PHONE, true));

        MockHttpServletRequest unknownCookieFallsBack = request("Mozilla/5.0 DesktopBrowser", "?1");
        unknownCookieFallsBack.setCookies(new Cookie(ViewModeService.COOKIE_NAME, "watch"));
        assertThat(svc.resolve(unknownCookieFallsBack)).isEqualTo(new ViewModeService.Resolution(ViewMode.PHONE, false));
    }

    private static MockHttpServletRequest request(String userAgent, @Nullable String mobileHint) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/issues");
        request.addHeader(HttpHeaders.USER_AGENT, userAgent);
        if (mobileHint != null) {
            request.addHeader("Sec-CH-UA-Mobile", mobileHint);
        }
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5820")
    @Test
    @DisplayName("applyPreference writes hardened cookies, clears on auto, and blocks open-redirect returnTo values")
    void writesCookiesAndSanitizesReturnTo() {
        ViewModeService svc = service(Boolean.FALSE);

        MockHttpServletResponse resPhone = new MockHttpServletResponse();
        assertThat(svc.applyPreference("phone", "/issues?project=DEMO", resPhone))
                .isEqualTo("redirect:/issues?project=DEMO");
        assertThat(resPhone.getHeader(HttpHeaders.SET_COOKIE))
                .contains("LEDGER_ADMIN_VIEW=phone")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWG28")
    @Test
    @DisplayName("a return address outside ASCII is redirected to percent-encoded, so that a header can carry it")
    void aReturnAddressOutsideAsciiIsEncoded() {
        assertThat(service(Boolean.FALSE).applyPreference("phone", "/history?q=한글+%C3%A9 é", new MockHttpServletResponse()))
                .isEqualTo("redirect:/history?q=%ED%95%9C%EA%B8%80+%C3%A9 %C3%A9");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8662")
    @Test
    @DisplayName("a Silk tablet is a tablet, also when it asks for desktop sites, and a phone with Silk stays a phone")
    void aSilkTabletIsATablet() {
        ViewModeService svc = service(Boolean.TRUE);

        assertThat(svc.resolve(request("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Silk/120.4.1 like Chrome/120.0.0.0 Safari/537.36", "?0")).mode()).isEqualTo(ViewMode.TABLET);
        assertThat(svc.resolve(request("Mozilla/5.0 (Linux; Android 4.4.4; SD4930UR) AppleWebKit/537.36 (KHTML, like "
                + "Gecko) Silk/3.67 like Chrome/39.0.2171.93 Mobile Safari/537.36", null)).mode())
                .isEqualTo(ViewMode.PHONE);
    }
}
