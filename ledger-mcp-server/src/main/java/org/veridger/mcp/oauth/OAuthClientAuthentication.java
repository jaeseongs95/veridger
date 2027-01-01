// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import java.io.Serial;
import java.util.Collections;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.ClientOutcome;

/**
 * The client authentication of the token and revocation endpoints: the credentials of the request, checked by
 * {@link OAuthTokenService}. It takes the place of the converters and providers of the framework, which know no public
 * client that refreshes or revokes by its {@code client_id} and would store a secret anew.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthClientAuthentication implements AuthenticationConverter, AuthenticationProvider {

    private final OAuthTokenService tokens;

    /** A client by what its request carries, and after the check the client that it is. */
    static final class ClientToken extends AbstractAuthenticationToken {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient ClientCredentials credentials;
        private final transient @Nullable RegisteredClient client;

        private ClientToken(ClientCredentials credentials, @Nullable RegisteredClient client) {
            super(AuthorityUtils.NO_AUTHORITIES);
            this.credentials = credentials;
            this.client = client;
            setAuthenticated(client != null);
        }

        @Override
        public ClientCredentials getCredentials() {
            return credentials;
        }

        @Override
        public String getPrincipal() {
            return client == null ? "" : client.getClientId();
        }

        @Nullable RegisteredClient client() {
            return client;
        }
    }

    @Override
    public ClientToken convert(HttpServletRequest request) {
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        // several headers are one value that is no credential, as a repeated header of one field is
        String authorization = headers.isEmpty() ? null : String.join(",", headers);
        return new ClientToken(new ClientCredentials(authorization, request.getParameter("client_id"),
                request.getParameter("client_secret")), null);
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        ClientCredentials credentials = ((ClientToken) authentication).getCredentials();
        return switch (tokens.authenticate(credentials)) {
            case ClientOutcome.Rejected(var error) -> throw refusal(OAuthErrorCode.fromProtocolError(error));
            case ClientOutcome.Accepted(var clientId) -> new ClientToken(credentials, registered(clientId));
        };
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return ClientToken.class.isAssignableFrom(authentication);
    }

    /** The exception that {@link OAuthRefusalHandler} answers with the error code. */
    static OAuth2AuthenticationException refusal(OAuthErrorCode code) {
        return new OAuth2AuthenticationException(code.wireValue());
    }

    // the framework asks for its own picture of the client in the answer of the token endpoint; nothing reads it
    private static RegisteredClient registered(String clientId) {
        return RegisteredClient.withId(clientId)
                .clientId(clientId)
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .build();
    }
}
