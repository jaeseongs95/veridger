// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

/** Command for {@code ledger_rule_decide}. */
public record RuleDecideCommand(String operationKey, String projectId, String proposalId, String decision,
        String reason, Long expectedVersion) implements WriteCommand {
}
