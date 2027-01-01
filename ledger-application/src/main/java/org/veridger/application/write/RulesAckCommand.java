// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/** Command for {@code ledger_rules_ack}. */
public record RulesAckCommand(@Nullable String operationKey, String projectId, @Nullable Long rulesRev,
        @Nullable String rulesSha256)
        implements WriteCommand {

    private static final String FIXED_REASON = "Acknowledged current project work rules revision";

    @Override
    public String reason() {
        return FIXED_REASON;
    }
}
