// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/** Command for {@code ledger_rules_publish}. */
public record RulesPublishCommand(@Nullable String operationKey, String projectId, @Nullable Long expectedDraftRev,
        String reason)
        implements WriteCommand {
}
