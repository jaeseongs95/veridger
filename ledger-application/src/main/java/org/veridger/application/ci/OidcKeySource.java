// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.security.PublicKey;
import java.util.List;
import java.util.Objects;

/**
 * Port for resolving OIDC issuer public signing keys (JWKS). Production wires {@link HttpOidcKeySource}; tests supply
 * deterministic stubs without network access.
 */
public interface OidcKeySource {

    /** A single parsed public signing key from an issuer's JWKS document. */
    record VerificationKey(String kid, String alg, PublicKey publicKey) {
        public VerificationKey {
            Objects.requireNonNull(publicKey, "publicKey");
        }
    }

    /**
     * Resolves candidate public signing keys for {@code issuer}. If {@code kid} is non-null and absent from the cached
     * key set, the implementation may trigger a rate-limited refresh.
     */
    List<VerificationKey> resolveKeys(String issuer, String kid, boolean allowPrivateJwks);
}
