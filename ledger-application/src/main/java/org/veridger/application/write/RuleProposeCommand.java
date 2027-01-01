// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Command for {@code ledger_rule_propose}. */
public record RuleProposeCommand(@Nullable String operationKey, String projectId, String setCode, String action,
        @Nullable String targetRuleId, @Nullable String title, @Nullable String body, @Nullable String level,
        @Nullable List<@Nullable String> phases, @Nullable String role, @Nullable String kind,
        @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overridesRuleId,
        String reason) implements WriteCommand {

    public static RuleProposeCommand of(@Nullable String operationKey, String projectId, String setCode, String action,
            @Nullable String targetRuleId, @Nullable String title, @Nullable String body, @Nullable String level,
            @Nullable List<@Nullable String> phases, @Nullable String role, @Nullable String kind,
            @Nullable String adrRef, @Nullable String sourceQuote, String reason) {
        return new RuleProposeCommand(operationKey, projectId, setCode, action, targetRuleId, title, body, level, phases, role, kind, adrRef,
                sourceQuote, null, reason);
    }
}
