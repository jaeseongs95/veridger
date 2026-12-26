// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;

/**
 * Single policy service enforcing the closed {@code rules_enforce} value set ({@code NONE}, {@code ACK}, {@code CHECK})
 * and the mutual invariant between {@code rules_enforce = CHECK} and {@code verification_required = true}.
 * Shared by the admin web, CLI, {@code ProjectAttributeService}, {@code ProjectService}, and write gates.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class WorkRuleEnforcementPolicy {

    private final ProjectAttrRepository attrs;
    private final VerificationRepository verifications;

    /** Validates a candidate {@code rules_enforce} code against the closed set. */
    @Transactional(readOnly = true)
    public RulesEnforce parseCandidate(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return RulesEnforce.NONE;
        }
        return RulesEnforce.parseStored(raw);
    }

    /**
     * Reads the {@code rules_enforce} setting in effect for a project, its own value or else the default of the definition,
     * failing closed with {@code VALIDATION_FAILED} on a value outside {@code NONE}/{@code ACK}/{@code CHECK}.
     */
    @Transactional(readOnly = true)
    public RulesEnforce currentForGate(String projectId) {
        return inEffect(projectId, attrs.findDefinition(ProjectAttrDef.RULES_ENFORCE).stream().toList());
    }

    private RulesEnforce inEffect(String projectId, List<ProjectAttrDef> definition) {
        return new ProjectAttributes(projectId, definition, attrs.values(projectId)).rulesEnforce();
    }

    /**
     * Verifies the default of the {@code rules_enforce} definition {@code wanted}: a mode of the closed set, and {@code CHECK}
     * only when no project that would take it keeps no verification records. The definition is locked first: a project that ends
     * its verification records, or its own value of {@code rules_enforce}, at the same moment is either seen here or waits and
     * then finds the new default.
     */
    public void requireDefaultAllowed(ProjectAttrDef wanted) {
        String raw = wanted.defaultValue();
        if (raw == null) {
            return;
        }
        RulesEnforce mode = RulesEnforce.find(raw)
                .orElseThrow(() -> ValidationException.invalid("default_val", ValidationReason.UNKNOWN_VALUE, raw));
        attrs.holdDefinition(ProjectAttrDef.RULES_ENFORCE);
        if (mode == RulesEnforce.CHECK && verifications.projectsWithoutVerification().stream()
                .anyMatch(project -> inEffect(project, List.of(wanted)) == RulesEnforce.CHECK)) {
            throw ValidationException.invalid("default_val", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
        }
    }

    /**
     * The mode of the default, for a project that is about to follow it. Caller MUST already hold the project row lock; the
     * definition stays locked until the transaction ends, so the default cannot change behind this answer.
     */
    public RulesEnforce defaultAfterProjectLock() {
        attrs.holdDefinition(ProjectAttrDef.RULES_ENFORCE);
        return parseCandidate(attrs.findDefinition(ProjectAttrDef.RULES_ENFORCE).map(ProjectAttrDef::defaultValue).orElse(null));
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
     * project row lock in the same transaction; the default of {@code rules_enforce} is locked too, as the project may follow it.
     */
    public void requireVerificationDisableAllowedAfterProjectLock(ProjectId projectId) {
        attrs.holdDefinition(ProjectAttrDef.RULES_ENFORCE);
        if (currentForGate(projectId.value()) == RulesEnforce.CHECK) {
            throw ValidationException.invalid("verification_required",
                    ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
        }
    }
}
