// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.security.PublicKey;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Port for resolving OIDC issuer public signing keys (JWKS). Production wires the HTTP adapter of the {@code http} package; tests supply
 * deterministic stubs without network access.
 */
public interface OidcKeySource {

    /** A single parsed public signing key from an issuer's JWKS document. */
    record VerificationKey(@Nullable String kid, @Nullable String alg, PublicKey publicKey) {
        public VerificationKey {
            Objects.requireNonNull(publicKey, "publicKey");
        }
    }

    /**
     * Resolves candidate public signing keys for {@code issuer}. If {@code kid} is non-null and absent from the cached
     * key set, the implementation may trigger a rate-limited refresh.
     */
    List<VerificationKey> resolveKeys(@Nullable String issuer, @Nullable String kid, boolean allowPrivateJwks);
}
