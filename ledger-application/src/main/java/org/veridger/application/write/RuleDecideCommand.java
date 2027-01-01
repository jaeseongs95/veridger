// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/** Command for {@code ledger_rule_decide}. */
public record RuleDecideCommand(@Nullable String operationKey, String projectId, String proposalId,
        @Nullable String decision,
        String reason, @Nullable Long expectedVersion) implements WriteCommand {
}
