// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.AuthorId;

/**
 * Vendor-neutral OIDC trust policy attached to one project ({@code test_oidc_trust}).
 */
public record OidcTrustPolicy(String id, String projectId, String label, String issuer, String audience,
        String subjectPattern, List<OidcClaimRule> claimRules, int allowSyncFlag, int allowPrivateJwksFlag,
        String refClaim, String commitClaim, OidcTrustState state, long version, String createdBy, Instant createdAt,
        String updatedBy, Instant updatedAt) {

    public OidcTrustPolicy {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(audience, "audience");
        Objects.requireNonNull(subjectPattern, "subjectPattern");
        claimRules = claimRules == null ? List.of() : List.copyOf(claimRules);
        if (allowSyncFlag != 0 && allowSyncFlag != 1) {
            throw ValidationException.invalid("allow_sync", ValidationReason.OUT_OF_RANGE, "0", "1");
        }
        if (allowPrivateJwksFlag != 0 && allowPrivateJwksFlag != 1) {
            throw ValidationException.invalid("allow_private_jwks", ValidationReason.OUT_OF_RANGE, "0", "1");
        }
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public boolean allowsSync() {
        return allowSyncFlag == 1;
    }

    public boolean allowsPrivateJwks() {
        return allowPrivateJwksFlag == 1;
    }

    public boolean isActive() {
        return state == OidcTrustState.ACTIVE;
    }

    public AuthorId authorId() {
        return AuthorId.of(AuthorId.CI_OIDC_PREFIX + id);
    }
}
