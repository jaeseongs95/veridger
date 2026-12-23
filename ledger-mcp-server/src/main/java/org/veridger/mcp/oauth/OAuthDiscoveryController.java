// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.JwkKey;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthResponseType;

/**
 * Serves RFC 9728 Protected Resource Metadata, RFC 8414 Authorization Server Metadata, and RFC 7517 / RFC 8037 Ed25519
 * JWKS documents.
 */
@RestController
@ConditionalOnOAuth
public class OAuthDiscoveryController {

    private static final List<String> BEARER_METHODS = List.of("header");
    private static final List<String> RESPONSE_TYPES = OAuthResponseType.wireValues();
    private static final List<String> GRANT_TYPES = OAuthGrantType.wireValues();
    private static final List<String> CLIENT_AUTH_METHODS = OAuthClientAuthMethod.wireValues();
    private static final List<String> CODE_CHALLENGE_METHODS = List.of("S256");

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProtectedResourceMetadata(
            @JsonProperty("resource") String resource,
            @JsonProperty("authorization_servers") List<String> authorizationServers,
            @JsonProperty("bearer_methods_supported") List<String> bearerMethodsSupported,
            @JsonProperty("scopes_supported") List<String> scopesSupported) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AuthorizationServerMetadata(
            @JsonProperty("issuer") String issuer,
            @JsonProperty("authorization_endpoint") String authorizationEndpoint,
            @JsonProperty("token_endpoint") String tokenEndpoint,
            @JsonProperty("revocation_endpoint") String revocationEndpoint,
            @JsonProperty("jwks_uri") String jwksUri,
            @JsonProperty("registration_endpoint") @Nullable String registrationEndpoint,
            @JsonProperty("scopes_supported") List<String> scopesSupported,
            @JsonProperty("response_types_supported") List<String> responseTypesSupported,
            @JsonProperty("grant_types_supported") List<String> grantTypesSupported,
            @JsonProperty("token_endpoint_auth_methods_supported") List<String> tokenEndpointAuthMethodsSupported,
            @JsonProperty("revocation_endpoint_auth_methods_supported") List<String> revocationEndpointAuthMethodsSupported,
            @JsonProperty("code_challenge_methods_supported") List<String> codeChallengeMethodsSupported) {
    }

    public record JwksDocument(@JsonProperty("keys") List<JwkKey> keys) {
    }

    private final OAuthEndpointPolicy policy;
    private final OAuthKeyBootstrapService bootstrap;
    private final OAuthKeyStore keyStore;

    public OAuthDiscoveryController(OAuthEndpointPolicy policy, OAuthKeyBootstrapService bootstrap,
            OAuthKeyStore keyStore) {
        this.policy = policy;
        this.bootstrap = bootstrap;
        this.keyStore = keyStore;
    }

    @GetMapping(path = {"/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/**"},
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProtectedResourceMetadata> protectedResourceMetadata() {
        if (policy.effectiveState() == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(new ProtectedResourceMetadata(
                policy.resourceUri(),
                List.of(policy.issuer()),
                BEARER_METHODS,
                OAuthUriPolicy.SUPPORTED_SCOPES));
    }

    @GetMapping(path = "/.well-known/oauth-authorization-server", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AuthorizationServerMetadata> authorizationServerMetadata() {
        if (policy.effectiveState() == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(new AuthorizationServerMetadata(
                policy.issuer(),
                policy.authorizationEndpoint(),
                policy.tokenEndpoint(),
                policy.revocationEndpoint(),
                policy.jwksUri(),
                policy.registrationEndpoint(),
                OAuthUriPolicy.SUPPORTED_SCOPES,
                RESPONSE_TYPES,
                GRANT_TYPES,
                CLIENT_AUTH_METHODS,
                CLIENT_AUTH_METHODS,
                CODE_CHALLENGE_METHODS));
    }

    @GetMapping(path = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JwksDocument> jwks() {
        if (policy.effectiveState() == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(new JwksDocument(
                keyStore.toJwks(bootstrap.listVerifyingKeys(policy.existingTokenRetentionWindow()))));
    }
}
