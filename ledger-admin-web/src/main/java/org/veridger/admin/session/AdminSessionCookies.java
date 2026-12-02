// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Objects;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Reads, writes, and clears the hardened {@code HttpOnly; SameSite=Strict} persistent admin authentication cookie
 * ({@value #COOKIE_NAME}) and session-family binding attribute.
 */
@Component
public class AdminSessionCookies {

    public static final String COOKIE_NAME = "LEDGER_ADMIN_AUTH";
    public static final String FAMILY_ID_ATTR = "org.veridger.admin.session.AdminSessionCookies.familyId";

    private final boolean secureCookie;
    private final String httpSessionCookieName;

    public AdminSessionCookies(ServerProperties server) {
        var sessionCookie = server.getServlet().getSession().getCookie();
        Boolean configuredSecure = sessionCookie.getSecure();
        this.secureCookie = configuredSecure == null || configuredSecure;
        this.httpSessionCookieName = sessionCookie.getName() == null ? "LEDGER_ADMIN_SESSION"
                : sessionCookie.getName();
    }

    public String extractRawToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (Objects.equals(COOKIE_NAME, cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    public void writeAuthCookie(HttpServletResponse response, String rawToken, long maxAgeSeconds) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, rawToken)
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Strict")
                .path("/")
                .maxAge(Math.max(1L, maxAgeSeconds))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void clearAuthCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Strict")
                .path("/")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void clearSessionCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(httpSessionCookieName, "")
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Strict")
                .path("/")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
