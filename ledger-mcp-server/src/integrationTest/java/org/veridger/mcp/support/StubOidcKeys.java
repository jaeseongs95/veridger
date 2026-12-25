// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ci.OidcKeySource;

/**
 * The signing keys of the OIDC issuers of the tests, in place of the documents that the product fetches from the issuer. A test names
 * the keys of its own issuer; every other issuer has none.
 */
public final class StubOidcKeys implements OidcKeySource {

    private final Map<String, OidcKeySource> byIssuer = new ConcurrentHashMap<>();

    public void put(String issuer, OidcKeySource keys) {
        byIssuer.put(issuer, keys);
    }

    @Override
    public List<VerificationKey> resolveKeys(@Nullable String issuer, @Nullable String kid, boolean allowPrivateJwks) {
        OidcKeySource keys = issuer == null ? null : byIssuer.get(issuer);
        return keys == null ? List.of() : keys.resolveKeys(issuer, kid, allowPrivateJwks);
    }
}
