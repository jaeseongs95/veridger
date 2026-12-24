// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.veridger.mcp.security.NoStoredCsrfTokens;

/**
 * The CSRF protection of the OAuth token, registration and revocation endpoints ({@code POST /oauth/token},
 * {@code /oauth/register}, {@code /oauth/revoke}).
 *
 * <p>A forged cross-site request can only act with what a browser attaches to it by itself. These endpoints take nothing of
 * that kind: their chain is stateless, has no session and no cookie, and authenticates a client only by what the request
 * itself carries (a PKCE verifier, a client secret, a refresh token). What is left to protect against is a page of another
 * origin that makes the browser send such a request; that is decided by the origin of the request, the standard check for a
 * stateless endpoint. Spring Security's CSRF filter stays on for the chain with its default rule (every method except GET,
 * HEAD, TRACE and OPTIONS), and its token is bound to that check: no token is kept anywhere (the chain is stateless), and a
 * request presents the token only when it carries no Origin header or exactly one allowed origin, the rule of {@code /mcp}.
 * Any other request meets a random token that it cannot present, and the filter answers it with 403 before the endpoint
 * runs. Nothing is read from the body or a parameter.
 */
@NullMarked
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OAuthEndpointCsrf {

    /** The repository that keeps no token: each request gets a new random one. */
    static CsrfTokenRepository repository() {
        return new NoStoredCsrfTokens();
    }

    /** The handler that lets a request present the token only when its origin is allowed. */
    static CsrfTokenRequestHandler handler(Predicate<HttpServletRequest> allowedOrigin) {
        return new OriginBoundHandler(allowedOrigin);
    }

    @RequiredArgsConstructor
    private static final class OriginBoundHandler extends CsrfTokenRequestAttributeHandler {

        private final Predicate<HttpServletRequest> allowedOrigin;

        @Override
        public @Nullable String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
            return allowedOrigin.test(request) ? csrfToken.getToken() : null;
        }
    }
}
