// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;

/**
 * Authenticated CI caller resolved from a project upload token ({@code vdu_}) or a short-lived OIDC exchange token
 * ({@code vdc_}). Every field is bound to a live database record that is re-verified inside each write and chunk step.
 */
public record CiCaller(AuthorId authorId, String credentialId, String projectId, @Nullable String milestoneId,
        boolean allowSync, @Nullable String ciSubject, @Nullable String ciRef, @Nullable String ciCommit, boolean oidc) {

    public CiCaller {
        Objects.requireNonNull(authorId, "authorId");
        Objects.requireNonNull(credentialId, "credentialId");
        Objects.requireNonNull(projectId, "projectId");
    }

    /** Verifies this caller is bound to {@code targetProject} and permitted for {@code requiredScope}. */
    public void requireAccess(String targetProject, Scope requiredScope) {
        if (!Objects.equals(projectId, targetProject)) {
            throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                    java.util.List.of(requiredScope.token(), targetProject));
        }
        if (requiredScope == Scope.TEST_UPLOAD) {
            return;
        }
        if (requiredScope == Scope.TEST_SYNC && allowSync) {
            return;
        }
        throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                java.util.List.of(requiredScope.token(), projectId));
    }

    /** Verifies a milestone-scoped upload token matches the target milestone ID. */
    public void requireMilestone(String targetMilestoneId) {
        if (milestoneId != null && !Objects.equals(milestoneId, targetMilestoneId)) {
            throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                    java.util.List.of(Scope.TEST_UPLOAD.token(), targetMilestoneId));
        }
    }
}
