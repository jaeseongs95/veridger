// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/**
 * Records one run of test cases of a milestone, in one of three ways: with its results written inline (1 to
 * {@value TestResultsOperation#MAX_RESULTS}, published at once: for manual cases and small suites); with {@code upload}, which
 * begins a run whose results come as a file over HTTP; or with {@code ingestId}, which reads that file and publishes the run. The
 * run is bound to the head revision of the plan. A run key, when given, names the run: the same key with the same results (or
 * the same file) answers the run again, and with other results is refused.
 */
public record TestResultsCommand(String operationKey, String projectId, String milestoneId, String milestone,
        String runKey, String environment, List<ResultInput> results, UploadInput upload, String ingestId, String reason)
        implements WriteCommand {

    /** Inline results only, as the tools wrote them before files could be uploaded. */
    public TestResultsCommand(String operationKey, String projectId, String milestoneId, String milestone, String runKey,
            String environment, List<ResultInput> results, String reason) {
        this(operationKey, projectId, milestoneId, milestone, runKey, environment, results, null, null, reason);
    }

    /**
     * The file that is to bring the results: its size in bytes, its SHA-256 and its format ({@code JUNIT_XML} or
     * {@code TEST_NDJSON}).
     */
    public record UploadInput(Long size, String sha256, String format) {
    }

    /**
     * One result: the case by its id or its key, {@code PASS}, {@code FAIL}, {@code ERROR} or {@code SKIP}, whether it passed
     * only on a retry, how many attempts it took, how long it ran and a message.
     */
    public record ResultInput(String caseId, String key, String outcome, Boolean flaky, Integer attempts, Long durationMs,
            String message) {
    }
}
