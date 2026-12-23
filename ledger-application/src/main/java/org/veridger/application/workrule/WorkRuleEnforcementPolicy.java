// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;

/**
 * Single policy service enforcing the closed {@code rules_enforce} value set ({@code NONE}, {@code ACK}, {@code CHECK})
 * and the mutual invariant between {@code rules_enforce = CHECK} and {@code verification_required = true}.
 * Shared by the admin web, CLI, {@code ProjectAttributeService}, {@code ProjectService}, and write gates.
 */
@Service
@Transactional
public class WorkRuleEnforcementPolicy {

    private final ProjectAttrRepository attrs;
    private final VerificationRepository verifications;

    public WorkRuleEnforcementPolicy(ProjectAttrRepository attrs, VerificationRepository verifications) {
        this.attrs = attrs;
        this.verifications = verifications;
    }

    /** Validates a candidate {@code rules_enforce} code against the closed set. */
    @Transactional(readOnly = true)
    public RulesEnforce parseCandidate(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return RulesEnforce.NONE;
        }
        return RulesEnforce.parseStored(raw);
    }

    /**
     * Reads the current {@code rules_enforce} setting for a project, failing closed with {@code VALIDATION_FAILED} if a
     * stored value outside {@code NONE}/{@code ACK}/{@code CHECK} is present.
     */
    @Transactional(readOnly = true)
    public RulesEnforce currentForGate(String projectId) {
        List<ProjectAttrValue> values = attrs.values(projectId);
        Optional<String> stored = values.stream()
                .filter(v -> Objects.equals(ProjectAttrDef.RULES_ENFORCE, v.attr()))
                .map(v -> v.code() == null ? null : v.code().value())
                .filter(Objects::nonNull)
                .findFirst();
        return stored.map(RulesEnforce::parseStored).orElse(RulesEnforce.NONE);
    }

    /**
     * Verifies {@code rules_enforce = CHECK} is allowed for {@code projectId}. Caller MUST already hold the project row
     * lock ({@code ProjectPinner.pin} or conditional {@code project} update) in the same transaction so concurrent
     * {@code verification_required = false} updates serialize cleanly.
     */
    public void requireConsistentAfterProjectLock(ProjectId projectId, RulesEnforce targetEnforce) {
        if (targetEnforce == RulesEnforce.CHECK && !verifications.verifyRequired(projectId.value())) {
            throw ValidationException.invalid("attributes." + ProjectAttrDef.RULES_ENFORCE,
                    ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
        }
    }

    /**
     * Verifies {@code verification_required} may be disabled for {@code projectId}. Caller MUST already hold the
     * project row lock in the same transaction.
     */
    public void requireVerificationDisableAllowedAfterProjectLock(ProjectId projectId) {
        if (currentForGate(projectId.value()) == RulesEnforce.CHECK) {
            throw ValidationException.invalid("verification_required",
                    ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
        }
    }
}
