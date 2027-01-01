// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Serial;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenRequest;
import org.veridger.domain.rule.OAuthGrantType;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code authorization_code} and {@code refresh_token} grants of the token endpoint: the request, the exchange by
 * {@link OAuthTokenService}, and the answer. It has no transaction of its own: a refusal is thrown after the service
 * has committed, so that the revocation of a reused code or token stays.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthTokenGrant implements AuthenticationConverter, AuthenticationProvider, AuthenticationSuccessHandler {

    private static final String ISSUED = "issued";

    private final OAuthEndpointPolicy policy;
    private final OAuthTokenService tokens;
    private final JsonMapper json;

    private static final class GrantToken extends AbstractAuthenticationToken {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient OAuthClientAuthentication.ClientToken client;
        private final transient TokenRequest request;

        private GrantToken(OAuthClientAuthentication.ClientToken client, TokenRequest request) {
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
    public @Nullable Authentication convert(HttpServletRequest request) {
        String grantType = request.getParameter("grant_type");
        if (OAuthGrantType.fromWireValue(grantType).isEmpty()) {
            return null;
        }
        OAuthClientAuthentication.ClientToken client = (OAuthClientAuthentication.ClientToken) Objects
                .requireNonNull(SecurityContextHolder.getContext().getAuthentication(), "no authenticated client");
        return new GrantToken(client, new TokenRequest(grantType, request.getParameter("code"),
                request.getParameter("redirect_uri"), request.getParameter("code_verifier"),
                request.getParameter("refresh_token"), request.getParameter("resource"),
                request.getParameter("scope"), client.getCredentials(), policy.tokenPolicy()));
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        GrantToken grant = (GrantToken) authentication;
        return switch (tokens.exchange(grant.request)) {
            case TokenOutcome.Rejected(var error) ->
                throw OAuthClientAuthentication.refusal(OAuthErrorCode.fromProtocolError(error));
            case TokenOutcome.Issued issued -> new OAuth2AccessTokenAuthenticationToken(
                    Objects.requireNonNull(grant.client.client()), grant.client,
                    new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, issued.accessToken(), null, null),
                    null, Map.of(ISSUED, issued));
        };
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return GrantToken.class.isAssignableFrom(authentication);
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        TokenOutcome.Issued issued = (TokenOutcome.Issued) Objects.requireNonNull(
                ((OAuth2AccessTokenAuthenticationToken) authentication).getAdditionalParameters().get(ISSUED));
        ServletServerHttpResponse answer = new ServletServerHttpResponse(response);
        answer.getHeaders().setCacheControl(CacheControl.noStore());
        answer.getHeaders().set(HttpHeaders.PRAGMA, "no-cache");
        new JacksonJsonHttpMessageConverter(json).write(new TokenResponseBody(issued.accessToken(),
                issued.tokenType(), issued.expiresIn(), issued.refreshToken(), issued.scope()),
                MediaType.APPLICATION_JSON, answer);
    }
}
