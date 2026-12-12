// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/**
 * Records and publishes one run of test cases of a milestone with its results written inline (1 to
 * {@value TestResultsOperation#MAX_RESULTS}): for manual cases and small suites. The run is bound to the head revision of the plan.
 * A run key, when given, names the run: the same key with the same results answers the run again, and with other results is
 * refused.
 */
public record TestResultsCommand(String operationKey, String projectId, String milestoneId, String milestone,
        String runKey, String environment, List<ResultInput> results, String reason) implements WriteCommand {

    /**
     * One result: the case by its id or its key, {@code PASS}, {@code FAIL}, {@code ERROR} or {@code SKIP}, whether it passed
     * only on a retry, how many attempts it took, how long it ran and a message.
     */
    public record ResultInput(String caseId, String key, String outcome, Boolean flaky, Integer attempts, Long durationMs,
            String message) {
    }
}
