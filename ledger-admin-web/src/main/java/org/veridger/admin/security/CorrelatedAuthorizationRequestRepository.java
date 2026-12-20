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
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.veridger.domain.value.Sha256;

/**
 * Keeps the OpenID Connect authorization requests of the sign-in on the server, found again by a short-lived
 * {@code SameSite=Lax} correlation cookie, so the cross-site callback of the provider ({@code GET /login/oauth2/code/*})
 * finds its request although the session cookie is {@code SameSite=Strict} and is not sent with it. No HTTP session is made
 * or read: the start of a sign-in by nobody signed in makes none.
 *
 * <p>The cookie carries only an opaque 256-bit random token scoped to {@code /login/oauth2/code}; the request itself (with the
 * PKCE verifier and the nonce) stays in memory, keyed by {@code sha256(token)} and the {@code state}, so concurrent login tabs
 * of one browser share the cookie without overwriting each other. A request is used once and lives {@link #TTL}; at most
 * {@link #MAX_ENTRIES} are kept, and when that bound is reached the request that expires first gives way. The requests are
 * lost on a restart, which ends the sign-ins in progress.
 *
 * <p>The request taken by the callback stays readable for the rest of that request ({@link #taken}), so the success handler
 * reads what the start of the sign-in attached to it (the step-up re-authentication of {@code OidcReauthSupport}) without a
 * session the callback does not bring.
 */
@Component
public class CorrelatedAuthorizationRequestRepository implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    public static final String COOKIE_NAME = "LEDGER_OAUTH2_AUTH_REQ";
    private static final String TAKEN_ATTRIBUTE = CorrelatedAuthorizationRequestRepository.class.getName() + ".taken";
    static final Duration TTL = Duration.ofMinutes(5);
    static final int MAX_ENTRIES = 1024;
    private static final String COOKIE_PATH = "/login/oauth2/code";
    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final Requests requests = new Requests();
    private final Clock clock;
    private final boolean secureCookie;

    public CorrelatedAuthorizationRequestRepository(Clock clock, ServerProperties server) {
        this.clock = clock;
        Boolean configuredSecure = server.getServlet().getSession().getCookie().getSecure();
        this.secureCookie = configuredSecure == null || configuredSecure;
    }

    /** The authorization request the callback of {@code request} took from this repository, or null when it took none. */
    public static @Nullable OAuth2AuthorizationRequest taken(HttpServletRequest request) {
        return request.getAttribute(TAKEN_ATTRIBUTE) instanceof OAuth2AuthorizationRequest taken ? taken : null;
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        String state = state(request);
        String token = readCookie(request);
        if (state == null || token == null) {
            return null;
        }
        return requests.get(tokenKey(token), state, clock.instant());
    }

    @Override
    public void saveAuthorizationRequest(@Nullable OAuth2AuthorizationRequest authorizationRequest,
            HttpServletRequest request, HttpServletResponse response) {
        if (authorizationRequest == null) {
            removeAuthorizationRequest(request, response);
            return;
        }
        // as the framework's own session repository requires: a request to remember has a state
        String state = authorizationRequest.getState();
        Assert.hasText(state, "authorizationRequest.state cannot be empty");
        String token = readCookie(request);
        if (token == null || token.length() < TOKEN_BYTES) {
            byte[] raw = new byte[TOKEN_BYTES];
            random.nextBytes(raw);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        }
        requests.put(tokenKey(token), state, authorizationRequest, clock.instant());
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(request, token, TTL).toString());
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request,
            HttpServletResponse response) {
        String state = state(request);
        String token = readCookie(request);
        if (state == null || token == null) {
            return null;
        }
        Requests.Taken taken = requests.take(tokenKey(token), state, clock.instant());
        if (!taken.othersOfToken()) {
            // the last login tab of this browser is done: the correlation cookie goes
            response.addHeader(HttpHeaders.SET_COOKIE, cookie(request, "", Duration.ZERO).toString());
        }
        if (taken.request() != null) {
            request.setAttribute(TAKEN_ATTRIBUTE, taken.request());
        }
        return taken.request();
    }

    private ResponseCookie cookie(HttpServletRequest request, String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(secureCookie || request.isSecure())
                .sameSite("Lax")
                .path(cookiePath(request))
                .maxAge(maxAge)
                .build();
    }

    private static @Nullable String state(HttpServletRequest request) {
        String state = request.getParameter(OAuth2ParameterNames.STATE);
        return state == null || state.isBlank() ? null : state;
    }

    private static String tokenKey(String token) {
        return Sha256.ofText(token).hex();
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

    /**
     * The requests in memory, in the order they expire (every request lives {@link #TTL} from its save, so the order of the
     * saves), with the number of requests of each correlation token. One lock guards both: a sign-in is rare, and every
     * operation is constant time apart from dropping the expired requests at the head, each of which is dropped once.
     */
    private static final class Requests {

        private record Key(String token, String state) {
        }

        private record Entry(OAuth2AuthorizationRequest request, Instant expiresAt) {
        }

        /** What a removal found: the request when it was still live, and whether the token has other requests. */
        record Taken(@Nullable OAuth2AuthorizationRequest request, boolean othersOfToken) {
        }

        private final LinkedHashMap<Key, Entry> byExpiry = new LinkedHashMap<>();
        private final Map<String, Integer> perToken = new HashMap<>();

        synchronized @Nullable OAuth2AuthorizationRequest get(String token, String state, Instant now) {
            Entry entry = byExpiry.get(new Key(token, state));
            return entry != null && entry.expiresAt().isAfter(now) ? entry.request() : null;
        }

        synchronized void put(String token, String state, OAuth2AuthorizationRequest request, Instant now) {
            dropExpired(now);
            Key key = new Key(token, state);
            // a request saved again for the same tab moves to the end, as its new expiry is the latest
            if (byExpiry.containsKey(key)) {
                remove(key);
            }
            if (byExpiry.size() >= MAX_ENTRIES) {
                remove(byExpiry.keySet().iterator().next());
            }
            byExpiry.put(key, new Entry(request, now.plus(TTL)));
            perToken.merge(token, 1, Integer::sum);
        }

        synchronized Taken take(String token, String state, Instant now) {
            Entry entry = remove(new Key(token, state));
            OAuth2AuthorizationRequest live = entry != null && entry.expiresAt().isAfter(now) ? entry.request() : null;
            return new Taken(live, perToken.containsKey(token));
        }

        private void dropExpired(Instant now) {
            Iterator<Map.Entry<Key, Entry>> head = byExpiry.entrySet().iterator();
            while (head.hasNext()) {
                Map.Entry<Key, Entry> oldest = head.next();
                if (oldest.getValue().expiresAt().isAfter(now)) {
                    return;
                }
                head.remove();
                forget(oldest.getKey().token());
            }
        }

        private @Nullable Entry remove(Key key) {
            Entry removed = byExpiry.remove(key);
            if (removed != null) {
                forget(key.token());
            }
            return removed;
        }

        private void forget(String token) {
            perToken.computeIfPresent(token, (_, count) -> count == 1 ? null : count - 1);
        }
    }
}
