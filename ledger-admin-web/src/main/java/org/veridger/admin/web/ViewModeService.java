// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

/**
 * Resolves and persists the desktop/mobile shell mode from the explicit preference cookie ({@value #COOKIE_NAME}), the
 * {@code Sec-CH-UA-Mobile} Client Hint, and mobile browser tokens in {@code User-Agent}.
 */
@Service
public class ViewModeService {

    public static final String COOKIE_NAME = "LEDGER_ADMIN_VIEW";
    public static final String MODE_ATTR = ViewModeService.class.getName() + ".mode";
    public static final String OVERRIDDEN_ATTR = ViewModeService.class.getName() + ".overridden";

    private static final long MAX_AGE_SECONDS = 30L * 24L * 60L * 60L;
    private static final int MAX_RETURN_TO = 2048;
    private static final List<String> MOBILE_BROWSER_TOKENS = List.of(
            "mobi", "iphone", "ipod", "iemobile", "opera mini", "blackberry", "webos");

    /** Resolved mode and whether the owner explicitly overrode automatic header detection via cookie. */
    public record Resolution(ViewMode mode, boolean overridden) {
    }

    private final boolean secureCookie;

    public ViewModeService(ServerProperties server) {
        Boolean configuredSecure = server.getServlet().getSession().getCookie().getSecure();
        this.secureCookie = configuredSecure == null || configuredSecure;
    }

    /** Resolves the effective desktop/mobile shell mode for the incoming request. */
    public Resolution resolve(HttpServletRequest request) {
        if (request == null) {
            return new Resolution(ViewMode.DESKTOP, false);
        }
        ViewMode override = readCookieOverride(request);
        if (override != null) {
            return new Resolution(override, true);
        }
        String clientHint = request.getHeader("Sec-CH-UA-Mobile");
        if (clientHint != null) {
            String trimmed = clientHint.strip();
            if ("?1".equals(trimmed)) {
                return new Resolution(ViewMode.MOBILE, false);
            }
            if ("?0".equals(trimmed)) {
                return new Resolution(ViewMode.DESKTOP, false);
            }
        }
        String userAgent = request.getHeader(HttpHeaders.USER_AGENT);
        if (userAgent != null) {
            String lower = userAgent.toLowerCase(Locale.ROOT);
            for (String token : MOBILE_BROWSER_TOKENS) {
                if (lower.contains(token)) {
                    return new Resolution(ViewMode.MOBILE, false);
                }
            }
        }
        return new Resolution(ViewMode.DESKTOP, false);
    }

    /** Writes or clears the preference cookie and returns a safe relative redirect back to the current admin page. */
    public String applyPreference(String mode, String returnTo, HttpServletResponse response) {
        if ("desktop".equals(mode) || "mobile".equals(mode)) {
            writeCookie(response, mode, MAX_AGE_SECONDS);
        } else {
            writeCookie(response, "", 0L);
        }
        return "redirect:" + sanitizeReturnTo(returnTo);
    }

    /** Builds a safe relative path+query for the current GET request to return to after toggling view mode. */
    public String currentReturnPath(HttpServletRequest request) {
        if (request == null) {
            return "/";
        }
        String uri = request.getRequestURI();
        String query = request.getQueryString();
        String candidate = (query == null || query.isBlank()) ? uri : uri + "?" + query;
        return sanitizeReturnTo(candidate);
    }

    static String sanitizeReturnTo(String candidate) {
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

    private static ViewMode readCookieOverride(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())) {
                String value = cookie.getValue();
                if ("mobile".equals(value)) {
                    return ViewMode.MOBILE;
                }
                if ("desktop".equals(value)) {
                    return ViewMode.DESKTOP;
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
