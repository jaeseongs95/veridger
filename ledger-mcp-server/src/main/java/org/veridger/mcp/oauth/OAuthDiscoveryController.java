// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.JwkKey;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * Serves RFC 9728 Protected Resource Metadata and RFC 7517 / RFC 8037 Ed25519 JWKS documents.
 */
@RestController
@ConditionalOnOAuth
@RequiredArgsConstructor
public class OAuthDiscoveryController {

    private static final List<String> BEARER_METHODS = List.of("header");

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProtectedResourceMetadata(
            @JsonProperty("resource") String resource,
            @JsonProperty("authorization_servers") List<String> authorizationServers,
            @JsonProperty("bearer_methods_supported") List<String> bearerMethodsSupported,
            @JsonProperty("scopes_supported") List<String> scopesSupported) {
    }

    public record JwksDocument(@JsonProperty("keys") List<JwkKey> keys) {
    }

    private final OAuthEndpointPolicy policy;
    private final OAuthKeyBootstrapService bootstrap;
    private final OAuthKeyStore keyStore;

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

    @GetMapping(path = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JwksDocument> jwks() {
        if (policy.effectiveState() == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(new JwksDocument(
                keyStore.toJwks(bootstrap.listVerifyingKeys(policy.existingTokenRetentionWindow()))));
    }
}
