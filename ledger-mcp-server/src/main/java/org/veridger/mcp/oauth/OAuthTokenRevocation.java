// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.Serial;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.RevokeRequest;

/**
 * RFC 7009 token revocation by {@link OAuthTokenService}: the token of another client is answered like an unknown one,
 * and revoking an access token ends its whole connection.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthTokenRevocation
        implements AuthenticationConverter, AuthenticationProvider, AuthenticationSuccessHandler {

    private final OAuthEndpointPolicy policy;
    private final OAuthTokenService tokens;

    private static final class RevocationToken extends AbstractAuthenticationToken {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient Authentication client;
        private final transient RevokeRequest request;

        private RevocationToken(Authentication client, RevokeRequest request) {
            super(AuthorityUtils.NO_AUTHORITIES);
            this.client = client;
            this.request = request;
        }

        @Override
        public Object getCredentials() {
            return request;
        }

        @Override
        public Object getPrincipal() {
            return client;
        }
    }

    @Override
    public Authentication convert(HttpServletRequest request) {
        OAuthClientAuthentication.ClientToken client = (OAuthClientAuthentication.ClientToken) Objects
                .requireNonNull(SecurityContextHolder.getContext().getAuthentication(), "no authenticated client");
        return new RevocationToken(client, new RevokeRequest(request.getParameter("token"),
                request.getParameter("token_type_hint"), client.getCredentials(), policy.tokenPolicy()));
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        if (tokens.revoke(((RevocationToken) authentication).request) instanceof RevokeOutcome.Rejected(var error)) {
            throw OAuthClientAuthentication.refusal(OAuthErrorCode.fromProtocolError(error));
        }
        return authentication;
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return RevocationToken.class.isAssignableFrom(authentication);
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) {
        response.setStatus(HttpStatus.OK.value());
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
    }
}
