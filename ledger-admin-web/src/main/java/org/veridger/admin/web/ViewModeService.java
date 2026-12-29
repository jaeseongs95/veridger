// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;
import org.veridger.domain.value.Tokens;

/**
 * Resolves and persists the kind of device a page is made for (phone, tablet, desktop): the one the owner chose, which the
 * cookie {@value #COOKIE_NAME} keeps, else the one that {@code User-Agent} and {@code Sec-CH-UA-Mobile} name.
 */
@Service
public class ViewModeService {

    public static final String COOKIE_NAME = "LEDGER_ADMIN_VIEW";

    private static final long MAX_AGE_SECONDS = 30L * 24L * 60L * 60L;
    private static final int MAX_RETURN_TO = 2048;
    private static final List<String> TABLET_TOKENS = List.of("ipad", "tablet");
    private static final List<String> PHONE_TOKENS = List.of("mobi", "iphone", "ipod", "opera mini");

    /** Resolved mode and whether the owner explicitly overrode automatic header detection via cookie. */
    public record Resolution(ViewMode mode, boolean overridden) {
    }

    private final boolean secureCookie;

    public ViewModeService(ServerProperties server) {
        Boolean configuredSecure = server.getServlet().getSession().getCookie().getSecure();
        this.secureCookie = configuredSecure == null || configuredSecure;
    }

    /** Resolves the effective device shell mode for the incoming request. */
    public Resolution resolve(HttpServletRequest request) {
        ViewMode override = readCookieOverride(request);
        if (override != null) {
            return new Resolution(override, true);
        }
        return new Resolution(detected(request), false);
    }

    /**
     * The kind of device by its headers. A tablet is looked for first: Android names it only by leaving {@code Mobile} out, and
     * its browser says {@code Sec-CH-UA-Mobile: ?0} like a desktop. An iPad that asks for desktop sites is seen as a desktop here
     * and corrected by the page, which can ask the browser for its touch points.
     */
    private static ViewMode detected(HttpServletRequest request) {
        String userAgent = Objects.requireNonNullElse(request.getHeader(HttpHeaders.USER_AGENT), "").toLowerCase(Locale.ROOT);
        boolean phone = PHONE_TOKENS.stream().anyMatch(userAgent::contains);
        if (TABLET_TOKENS.stream().anyMatch(userAgent::contains) || (userAgent.contains("android") && !phone)) {
            return ViewMode.TABLET;
        }
        return phone || "?1".equals(request.getHeader("Sec-CH-UA-Mobile")) ? ViewMode.PHONE : ViewMode.DESKTOP;
    }

    /** Writes or clears the preference cookie and returns a safe relative redirect back to the current admin page. */
    public String applyPreference(@Nullable String mode, @Nullable String returnTo, HttpServletResponse response) {
        Tokens.find(mode, ViewMode.values()).ifPresentOrElse(
                chosen -> writeCookie(response, chosen.token(), MAX_AGE_SECONDS), () -> writeCookie(response, "", 0L));
        return "redirect:" + sanitizeReturnTo(returnTo);
    }

    static String sanitizeReturnTo(@Nullable String candidate) {
        if (candidate == null || candidate.isEmpty() || candidate.length() > MAX_RETURN_TO) {
            return "/";
        }
        if (candidate.charAt(0) != '/' || (candidate.length() > 1 && candidate.charAt(1) == '/')) {
            return "/";
        }
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '\\' || c == '#') {
                return "/";
            }
        }
        return candidate;
    }

    private static @Nullable ViewMode readCookieOverride(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())) {
                ViewMode chosen = Tokens.find(cookie.getValue(), ViewMode.values()).orElse(null);
                if (chosen != null) {
                    return chosen;
                }
            }
        }
        return null;
    }

    private void writeCookie(HttpServletResponse response, String value, long maxAgeSeconds) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAgeSeconds)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
