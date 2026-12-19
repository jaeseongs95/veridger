// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.util.Assert;
import org.springframework.stereotype.Component;
import org.veridger.domain.value.Sha256;

/**
 * Short-lived, {@code SameSite=Lax} cookie-bound {@link AuthorizationRequestRepository} so cross-site OIDC
 * callbacks ({@code GET /login/oauth2/code/*}) carry the authorization correlation handle even while the main
 * {@code LEDGER_ADMIN_SESSION} cookie stays strictly {@code SameSite=Strict}.
 *
 * <p>The cookie carries only an opaque 256-bit random token scoped to {@code /login/oauth2/code}; the actual
 * {@link OAuth2AuthorizationRequest} (containing PKCE verifier and nonce) remains server-side in a bounded TTL
 * map keyed by {@code sha256(token) + ":" + state} so concurrent login tabs do not clobber each other.
 * Falls back to {@link HttpSessionOAuth2AuthorizationRequestRepository} for session-seeded tests.
 */
@Component
public class CookieOAuth2AuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    public static final String COOKIE_NAME = "LEDGER_OAUTH2_AUTH_REQ";
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final int MAX_ENTRIES = 1024;
    private static final String COOKIE_PATH = "/login/oauth2/code";

    private record Entry(OAuth2AuthorizationRequest request, Instant expiresAt) {
    }

    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, Entry> store = new ConcurrentHashMap<>();
    private final HttpSessionOAuth2AuthorizationRequestRepository sessionFallback =
            new HttpSessionOAuth2AuthorizationRequestRepository();
    private final Clock clock;
    private final boolean secureCookie;

    public CookieOAuth2AuthorizationRequestRepository(Clock clock, ServerProperties server) {
        this.clock = clock;
        Boolean configuredSecure = server.getServlet().getSession().getCookie().getSecure();
        this.secureCookie = configuredSecure == null || configuredSecure;
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        String state = request.getParameter(OAuth2ParameterNames.STATE);
        if (state == null || state.isBlank()) {
            return null;
        }
        String token = readCookie(request);
        if (token != null) {
            Entry entry = store.get(entryKey(token, state));
            if (entry != null && entry.expiresAt().isAfter(clock.instant())) {
                return entry.request();
            }
        }
        return sessionFallback.loadAuthorizationRequest(request);
    }

    @Override
    public void saveAuthorizationRequest(@Nullable OAuth2AuthorizationRequest authorizationRequest,
            HttpServletRequest request, HttpServletResponse response) {
        if (authorizationRequest == null) {
            removeAuthorizationRequest(request, response);
            return;
        }
        evictExpired();
        String token = readCookie(request);
        if (token == null || token.length() < 32) {
            byte[] raw = new byte[32];
            random.nextBytes(raw);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        }
        if (store.size() >= MAX_ENTRIES) {
            evictOldest();
        }
        // as the framework's own session repository requires: a request to remember has a state
        String state = authorizationRequest.getState();
        Assert.hasText(state, "authorizationRequest.state cannot be empty");
        String key = entryKey(token, state);
        store.put(key, new Entry(authorizationRequest, clock.instant().plus(TTL)));
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, token)
                .httpOnly(true)
                .secure(secureCookie || request.isSecure())
                .sameSite("Lax")
                .path(cookiePath(request))
                .maxAge(TTL)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        sessionFallback.saveAuthorizationRequest(authorizationRequest, request, response);
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request,
            HttpServletResponse response) {
        String state = request.getParameter(OAuth2ParameterNames.STATE);
        OAuth2AuthorizationRequest removed = null;
        String token = readCookie(request);
        if (token != null && state != null && !state.isBlank()) {
            Entry entry = store.remove(entryKey(token, state));
            if (entry != null && entry.expiresAt().isAfter(clock.instant())) {
                removed = entry.request();
            }
            // Clear the correlation cookie if no other concurrent tab entry remains for this token
            String prefix = Sha256.ofText(token).hex() + ":";
            boolean hasOther = store.keySet().stream().anyMatch(k -> k.startsWith(prefix));
            if (!hasOther) {
                ResponseCookie clear = ResponseCookie.from(COOKIE_NAME, "")
                        .httpOnly(true)
                        .secure(secureCookie || request.isSecure())
                        .sameSite("Lax")
                        .path(cookiePath(request))
                        .maxAge(0)
                        .build();
                response.addHeader(HttpHeaders.SET_COOKIE, clear.toString());
            }
        }
        OAuth2AuthorizationRequest sessionRemoved = sessionFallback.removeAuthorizationRequest(request, response);
        return removed != null ? removed : sessionRemoved;
    }

    private static String entryKey(String token, String state) {
        return Sha256.ofText(token).hex() + ":" + state;
    }

    private static @Nullable String readCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        byte[] expectedName = COOKIE_NAME.getBytes(StandardCharsets.UTF_8);
        for (Cookie cookie : cookies) {
            String name = cookie.getName();
            if (name != null && MessageDigest.isEqual(expectedName, name.getBytes(StandardCharsets.UTF_8))
                    && cookie.getValue() != null && !cookie.getValue().isBlank()) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static String cookiePath(HttpServletRequest request) {
        String ctx = request.getContextPath();
        return (ctx == null || ctx.isEmpty()) ? COOKIE_PATH : ctx + COOKIE_PATH;
    }

    private void evictExpired() {
        Instant now = clock.instant();
        store.entrySet().removeIf(e -> !e.getValue().expiresAt().isAfter(now));
    }

    private void evictOldest() {
        Iterator<Map.Entry<String, Entry>> it = store.entrySet().iterator();
        if (it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
