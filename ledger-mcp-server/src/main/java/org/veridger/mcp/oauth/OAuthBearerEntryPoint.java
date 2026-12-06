// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * Renders 401 Bearer challenges on {@code /mcp}, advertising the configured public RFC 9728
 * {@code resource_metadata} URL when OAuth 2.1 is enabled (even behind a loopback-bound reverse proxy) and omitting it
 * when OAuth 2.1 is disabled.
 */
@Component
public final class OAuthBearerEntryPoint implements AuthenticationEntryPoint {

    private final BearerTokenAuthenticationEntryPoint delegate = new BearerTokenAuthenticationEntryPoint();

    public OAuthBearerEntryPoint(OAuthEndpointPolicy policy) {
        if (policy.enabled()) {
            String metadataUrl = policy.protectedResourceMetadataUrl();
            delegate.setResourceMetadataParameterResolver(ignored -> metadataUrl);
        } else {
            delegate.setResourceMetadataParameterResolver(ignored -> null);
        }
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException authException) {
        delegate.commence(request, response, authException);
    }
}
