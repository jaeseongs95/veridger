// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.List;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.springframework.security.oauth2.server.resource.OAuth2ProtectedResourceMetadata;
import org.veridger.application.oauth.OAuthUriPolicy;

/**
 * The protected resource metadata (RFC 9728) of the MCP endpoint, in place of what the framework would derive from the
 * request: the resource and the issuer are those of the server's settings.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthResourceMetadata implements Consumer<OAuth2ProtectedResourceMetadata.Builder> {

    private static final List<String> BEARER_METHODS = List.of("header");

    private final OAuthEndpointPolicy policy;

    @Override
    public void accept(OAuth2ProtectedResourceMetadata.Builder metadata) {
        metadata.claims(claims -> {
            claims.clear();
            claims.put("resource", policy.resourceUri());
            claims.put("authorization_servers", List.of(policy.issuer()));
            claims.put("bearer_methods_supported", BEARER_METHODS);
            claims.put("scopes_supported", OAuthUriPolicy.SUPPORTED_SCOPES);
        });
    }
}
