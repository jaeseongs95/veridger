// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Records one observed occurrence under an issue. {@code attachmentId} is an optional attachment bundle owned by the
 * recording author.
 */
public record RecordCaseCommand(@Nullable String operationKey, String issueId, @Nullable String observation,
        @Nullable String reason,
        @Nullable String evidence, @Nullable String sourceQuote, @Nullable String observedAt,
        @Nullable String attachmentId) implements WriteCommand {

    public static RecordCaseCommand of(@Nullable String operationKey, String issueId, @Nullable String observation,
            @Nullable String reason,
            @Nullable String evidence, @Nullable String sourceQuote, @Nullable String observedAt) {
        return new RecordCaseCommand(operationKey, issueId, observation, reason, evidence, sourceQuote, observedAt, null);
    }
}
