// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthResponseType;

/**
 * The authorization server metadata (RFC 8414) of this server, in place of what the framework would advertise: it names
 * grants and methods that this server does not have, and the authorization endpoint of this server is of another
 * origin, the administration web.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthServerMetadata implements Consumer<OAuth2AuthorizationServerMetadata.Builder> {

    private static final List<String> RESPONSE_TYPES = OAuthResponseType.wireValues();
    private static final List<String> GRANT_TYPES = OAuthGrantType.wireValues();
    private static final List<String> CLIENT_AUTH_METHODS = OAuthClientAuthMethod.wireValues();
    private static final List<String> CODE_CHALLENGE_METHODS = List.of("S256");

    private final OAuthEndpointPolicy policy;

    @Override
    public void accept(OAuth2AuthorizationServerMetadata.Builder metadata) {
        metadata.claims(claims -> {
            claims.clear();
            claims.put("issuer", policy.issuer());
            claims.put("authorization_endpoint", policy.authorizationEndpoint());
            claims.put("token_endpoint", policy.tokenEndpoint());
            claims.put("revocation_endpoint", policy.revocationEndpoint());
            claims.put("jwks_uri", policy.jwksUri());
            putRegistration(claims);
            claims.put("scopes_supported", OAuthUriPolicy.SUPPORTED_SCOPES);
            claims.put("response_types_supported", RESPONSE_TYPES);
            claims.put("grant_types_supported", GRANT_TYPES);
            claims.put("token_endpoint_auth_methods_supported", CLIENT_AUTH_METHODS);
            claims.put("revocation_endpoint_auth_methods_supported", CLIENT_AUTH_METHODS);
            claims.put("code_challenge_methods_supported", CODE_CHALLENGE_METHODS);
        });
    }

    private void putRegistration(Map<String, Object> claims) {
        String registration = policy.registrationEndpoint();
        if (registration != null) {
            claims.put("registration_endpoint", registration);
        }
    }
}
