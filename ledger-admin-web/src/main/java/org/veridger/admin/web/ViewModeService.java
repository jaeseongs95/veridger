// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;
import org.veridger.domain.value.HeaderAddress;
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
    /** Browsers that name neither "tablet" nor, on a tablet, "Mobile": Android, and Amazon Silk, also when it asks for desktop sites. */
    private static final List<String> TABLET_UNLESS_PHONE_TOKENS = List.of("android", "silk/");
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
     * The kind of device by its headers. A tablet is looked for first: Android and Silk name it only by leaving {@code Mobile} out, and
     * its browser says {@code Sec-CH-UA-Mobile: ?0} like a desktop. An iPad that asks for desktop sites is seen as a desktop here
     * and corrected by the page, which can ask the browser for its touch points.
     */
    private static ViewMode detected(HttpServletRequest request) {
        String userAgent = Objects.requireNonNullElse(request.getHeader(HttpHeaders.USER_AGENT), "").toLowerCase(Locale.ROOT);
        boolean phone = PHONE_TOKENS.stream().anyMatch(userAgent::contains);
        if (TABLET_TOKENS.stream().anyMatch(userAgent::contains) || (!phone
                && TABLET_UNLESS_PHONE_TOKENS.stream().anyMatch(userAgent::contains))) {
            return ViewMode.TABLET;
        }
        return phone || "?1".equals(request.getHeader("Sec-CH-UA-Mobile")) ? ViewMode.PHONE : ViewMode.DESKTOP;
    }

    /** Writes or clears the preference cookie and returns a safe relative redirect back to the current admin page. */
    public String applyPreference(@Nullable String mode, @Nullable String returnTo, HttpServletResponse response) {
        Tokens.find(mode, ViewMode.values()).ifPresentOrElse(
                chosen -> writeCookie(response, chosen.token(), MAX_AGE_SECONDS), () -> writeCookie(response, "", 0L));
        return "redirect:" + HeaderAddress.ascii(sanitizeReturnTo(returnTo));
    }

    static String sanitizeReturnTo(@Nullable String candidate) {
        return candidate != null && isLocalAddress(candidate) ? candidate : "/";
    }

    /**
     * Whether an address that a request sent leads to a page of this server: a path, never "//host" or a scheme, without a
     * control character, a backslash (a browser reads it as a slash) or a fragment, and no longer than {@value #MAX_RETURN_TO}.
     */
    public static boolean isLocalAddress(String candidate) {
        return candidate.startsWith("/") && !candidate.startsWith("//") && candidate.length() <= MAX_RETURN_TO
                && candidate.chars().noneMatch(c -> Character.isISOControl(c) || c == '\\' || c == '#');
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
