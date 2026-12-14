// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/** Command for {@code ledger_rule_propose}. */
public record RuleProposeCommand(String operationKey, String projectId, String setCode, String action,
        String targetRuleId, String title, String body, String level, List<String> phases, String role, String kind,
        String adrRef, String sourceQuote, String overridesRuleId, String reason) implements WriteCommand {

    public RuleProposeCommand(String operationKey, String projectId, String setCode, String action,
            String targetRuleId, String title, String body, String level, List<String> phases, String role,
            String kind, String adrRef, String sourceQuote, String reason) {
        this(operationKey, projectId, setCode, action, targetRuleId, title, body, level, phases, role, kind, adrRef,
                sourceQuote, null, reason);
    }
}
