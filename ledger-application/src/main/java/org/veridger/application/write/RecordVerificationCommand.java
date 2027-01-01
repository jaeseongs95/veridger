// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Records how issues, specifications or tasks of one project were verified: the targets, the method, the check items
 * (1 to 200, each with what was checked, how, what was expected, what was found, and its outcome), the overall result, when and
 * where it was performed, and sealed evidence attachments of the recording author (0 to 20).
 */
public record RecordVerificationCommand(@Nullable String operationKey, String projectId,
        @Nullable List<@Nullable TargetInput> targets, String methodSummary, @Nullable List<@Nullable ItemInput> items,
        String result, @Nullable String reason, @Nullable String performedAt, @Nullable String environment,
        @Nullable List<@Nullable String> attachmentIds) implements WriteCommand {

    /** One target: {@code issue}, {@code spec} or {@code task} and its id. */
    public record TargetInput(@Nullable String entity, @Nullable String id) {
    }

    /** One check item; {@code outcome} is {@code PASS}, {@code FAIL} or {@code NA}; optional {@code ruleId}. */
    public record ItemInput(@Nullable String what, @Nullable String how, @Nullable String expected,
            @Nullable String actual, @Nullable String outcome, @Nullable String ruleId) {

        public static ItemInput of(@Nullable String what, @Nullable String how, @Nullable String expected,
                @Nullable String actual, @Nullable String outcome) {
            return new ItemInput(what, how, expected, actual, outcome, null);
        }
    }
}
