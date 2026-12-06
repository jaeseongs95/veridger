// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.Optional;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.mcp.security.AgentTokenProvider;

/**
 * Dual-path Bearer token authenticator for {@code /mcp}: verifies compact EdDSA access JWTs via
 * {@link OAuthTokenService#authenticateAccessToken} when OAuth 2.1 is enabled, and delegates non-JWS tokens to
 * {@link AgentTokenProvider} so local host-hook callers continue working identically.
 */
@Component
public final class McpBearerAuthenticationProvider implements AuthenticationProvider {

    private final AgentTokenProvider agentTokens;
    private final OAuthEndpointPolicy policy;
    private final OAuthTokenService oauthTokens;

    public McpBearerAuthenticationProvider(AgentTokenProvider agentTokens, OAuthEndpointPolicy policy,
            OAuthTokenService oauthTokens) {
        this.agentTokens = agentTokens;
        this.policy = policy;
        this.oauthTokens = oauthTokens;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        BearerTokenAuthenticationToken presented = (BearerTokenAuthenticationToken) authentication;
        String rawToken = presented.getToken();
        if (policy.enabled() && Ed25519Jws.looksLikeCompactJws(rawToken)) {
            Optional<AuthenticatedOAuthCaller> caller = oauthTokens.authenticateAccessToken(rawToken, policy.issuer(),
                    policy.resourceUri());
            if (caller.isEmpty()) {
                throw new BadCredentialsException("The OAuth access token is not valid.");
            }
            return new OAuthCallerAuthentication(caller.orElseThrow());
        }
        return agentTokens.authenticate(authentication);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return BearerTokenAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
