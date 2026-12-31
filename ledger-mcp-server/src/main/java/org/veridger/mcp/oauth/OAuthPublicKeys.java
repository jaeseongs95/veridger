// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Base64URL;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.JwkKey;

/**
 * The public keys that verify access tokens now (RFC 7517, RFC 8037), a retired key among them for as long as its
 * tokens.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthPublicKeys implements JWKSource<SecurityContext> {

    private final OAuthEndpointPolicy policy;
    private final OAuthKeyBootstrapService bootstrap;
    private final OAuthKeyStore keyStore;

    @Override
    public List<JWK> get(JWKSelector selector, @Nullable SecurityContext context) {
        return keyStore.toJwks(bootstrap.listVerifyingKeys(policy.existingTokenRetentionWindow())).stream()
                .map(OAuthPublicKeys::publicKey)
                .toList();
    }

    private static JWK publicKey(JwkKey key) {
        return new OctetKeyPair.Builder(Curve.parse(key.crv()), new Base64URL(key.x()))
                .keyUse(new KeyUse(key.use()))
                .algorithm(new Algorithm(key.alg()))
                .keyID(key.kid())
                .build();
    }
}
