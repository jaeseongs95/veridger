// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import jakarta.validation.constraints.Positive;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/** What a proposal does: it adds a rule, which has no target yet, or it changes or retires one version of an existing rule. */
public record WorkRuleProposalTarget(WorkRuleDraftAction action, @Nullable String ruleId, @Positive @Nullable Long baseVerNo)
        implements SelfConsistent {

    @Override
    public List<ValidationIssue> inconsistencies() {
        boolean adds = action == WorkRuleDraftAction.ADD;
        return new Inconsistencies()
                .when(adds == (ruleId != null), "target_rule_id", ValidationReason.SET_EXACTLY_FOR, "CHANGE, RETIRE")
                .when(adds == (baseVerNo != null), "base_ver_no", ValidationReason.SET_EXACTLY_FOR, "CHANGE, RETIRE")
                .list();
    }
}
