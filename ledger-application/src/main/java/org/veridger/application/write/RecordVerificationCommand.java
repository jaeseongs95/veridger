// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/**
 * Records how issues, specifications or tasks of one project were verified: the targets (1 to 50), the method, the check items
 * (1 to 200, each with what was checked, how, what was expected, what was found, and its outcome), the overall result, when and
 * where it was performed, and sealed evidence attachments of the recording author (0 to 20).
 */
public record RecordVerificationCommand(String operationKey, String projectId, List<TargetInput> targets,
        String methodSummary, List<ItemInput> items, String result, String reason, String performedAt, String environment,
        List<String> attachmentIds) implements WriteCommand {

    /** One target: {@code issue}, {@code spec} or {@code task} and its id. */
    public record TargetInput(String entity, String id) {
    }

    /** One check item; {@code outcome} is {@code PASS}, {@code FAIL} or {@code NA}; optional {@code ruleId}. */
    public record ItemInput(String what, String how, String expected, String actual, String outcome, String ruleId) {

        public ItemInput(String what, String how, String expected, String actual, String outcome) {
            this(what, how, expected, actual, outcome, null);
        }
    }
}
