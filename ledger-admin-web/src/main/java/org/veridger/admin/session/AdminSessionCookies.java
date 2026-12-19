// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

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

    public @Nullable String extractRawToken(HttpServletRequest request) {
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

    /** Immediately invalidates any active {@link HttpSession}, clears security context, and expires both auth cookies. */
    public void invalidateCurrent(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
        clearSessionCookie(response);
        clearAuthCookie(response);
    }

    /** Finalizes single-session revocation, expiring local cookies and session state immediately on self-revocation. */
    public String completeRevoke(boolean selfRevoked, HttpServletRequest request, HttpServletResponse response,
            RedirectAttributes flash) {
        return complete(selfRevoked, request, response, flash, "flash.sessionRevoked", "redirect:/sessions");
    }

    /**
     * Finalizes the closing of a passkey: it ends every passkey session, so when the caller's own session was one of them
     * the session and both cookies end on this response, as with a self-revocation; any other session stays on the page.
     */
    public String completePasskeyRevoke(boolean callerClosed, HttpServletRequest request, HttpServletResponse response,
            RedirectAttributes flash) {
        return complete(callerClosed, request, response, flash, "flash.passkeyRevoked", "redirect:/passkeys");
    }

    /**
     * Finalizes a change of the session policy: a lower limit may have ended the caller's own session, which then ends on
     * this response like a self-revocation; otherwise the caller stays on the sessions page.
     */
    public String completePolicyUpdate(boolean callerEnded, HttpServletRequest request, HttpServletResponse response,
            RedirectAttributes flash) {
        return complete(callerEnded, request, response, flash, "flash.sessionPolicyUpdated", "redirect:/sessions");
    }

    /** Finalizes global revocation by invalidating the caller's own session and expiring both cookies on the response. */
    public String completeRevokeAll(HttpServletRequest request, HttpServletResponse response) {
        invalidateCurrent(request, response);
        return "redirect:/login?logout";
    }

    private String complete(boolean callerEnded, HttpServletRequest request, HttpServletResponse response,
            RedirectAttributes flash, String flashKey, String page) {
        if (callerEnded) {
            invalidateCurrent(request, response);
            return "redirect:/login?logout";
        }
        flash.addFlashAttribute("flashKey", flashKey);
        return page;
    }
}
