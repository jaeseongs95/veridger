// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * Renders 401 Bearer challenges on {@code /mcp}. When OAuth 2.1 is enabled the challenge advertises the configured public
 * RFC 9728 {@code resource_metadata} URL (even behind a loopback-bound reverse proxy). When it is disabled the entry point
 * is Spring Security's own, untouched: its default {@code resource_metadata} (the origin of the request) is the challenge
 * that a server without OAuth has always sent, so a default installation answers exactly as before.
 */
@Component
public final class OAuthBearerEntryPoint implements AuthenticationEntryPoint {

    private static final Logger LOG = LoggerFactory.getLogger(OAuthBearerEntryPoint.class);

    private final BearerTokenAuthenticationEntryPoint delegate = new BearerTokenAuthenticationEntryPoint();

    public OAuthBearerEntryPoint(OAuthEndpointPolicy policy) {
        if (policy.enabled()) {
            String metadataUrl = policy.protectedResourceMetadataUrl();
            delegate.setResourceMetadataParameterResolver(ignored -> metadataUrl);
        }
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException authException) {
        delegate.commence(request, response, authException);
        String reason = classifyReason(request, authException);
        int status = response == null ? HttpServletResponse.SC_UNAUTHORIZED : response.getStatus();
        LOG.info("mcp bearer challenge: status={} method={} reason={}",
                status, request == null ? "UNKNOWN" : request.getMethod(), reason);
    }

    private static String classifyReason(HttpServletRequest request, AuthenticationException authException) {
        String authorization = request == null ? null : request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || authorization.isBlank()) {
            return "missing_bearer_token";
        }
        if (authException instanceof OAuth2AuthenticationException oauthException
                && oauthException.getError() != null
                && oauthException.getError().getErrorCode() != null
                && !oauthException.getError().getErrorCode().isBlank()) {
            return oauthException.getError().getErrorCode();
        }
        return "authentication_failed";
    }
}
