// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.Optional;
import org.jspecify.annotations.NullMarked;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.BearerTokenErrorCodes;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.stereotype.Component;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.mcp.security.AgentTokenProvider;

/**
 * Dual-path Bearer token authenticator for {@code /mcp}: verifies compact EdDSA access JWTs via
 * {@link OAuthTokenService#authenticateAccessToken(String, OAuthTokenService.TokenPolicy)} when OAuth 2.1 is enabled, and delegates non-JWS tokens to
 * {@link AgentTokenProvider} so local host-hook callers continue working identically. A valid access token whose
 * scopes do not hold {@code mcp:tools} is refused as {@code insufficient_scope} (RFC 6750 section 3.1).
 */
@Component
@NullMarked
public final class McpBearerAuthenticationProvider implements AuthenticationProvider {

    private static final Logger LOG = LoggerFactory.getLogger(McpBearerAuthenticationProvider.class);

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
        if (CiAuthService.looksLikeCiToken(rawToken)) {
            LOG.info("mcp bearer auth rejected: reason=ci_token_forbidden_on_mcp");
            throw new BadCredentialsException("CI tokens cannot be used on the MCP endpoint.");
        }
        if (policy.enabled() && Ed25519Jws.looksLikeCompactJws(rawToken)) {
            if (policy.effectiveState() == OAuthOperationalState.OFF) {
                LOG.info("mcp bearer auth rejected: reason=oauth_off");
                throw new BadCredentialsException("OAuth authentication is turned off.");
            }
            Optional<AuthenticatedOAuthCaller> caller = oauthTokens.authenticateAccessToken(rawToken,
                    policy.tokenPolicy());
            if (caller.isEmpty()) {
                LOG.info("mcp bearer auth rejected: reason=invalid_access_token");
                throw new BadCredentialsException("The OAuth access token is not valid.");
            }
            if (!OAuthUriPolicy.containsScope(caller.orElseThrow().grantedScopes(), OAuthUriPolicy.SCOPE_MCP_TOOLS)) {
                // RFC 6750 section 3.1: a valid token without the scope the resource needs is answered 403
                // insufficient_scope, with the scope it needs, by the bearer entry point
                LOG.info("mcp bearer auth rejected: reason=insufficient_scope required={} author={}",
                        OAuthUriPolicy.SCOPE_MCP_TOOLS, caller.orElseThrow().authorId().value());
                throw new OAuth2AuthenticationException(new BearerTokenError(BearerTokenErrorCodes.INSUFFICIENT_SCOPE,
                        HttpStatus.FORBIDDEN, "The access token does not grant the mcp:tools scope.", null,
                        OAuthUriPolicy.SCOPE_MCP_TOOLS));
            }
            return new OAuthCallerAuthentication(caller.orElseThrow());
        }
        try {
            return agentTokens.authenticate(authentication);
        } catch (AuthenticationException failure) {
            LOG.info("mcp bearer auth rejected: reason=invalid_static_token");
            throw failure;
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return BearerTokenAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
