// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Records one run of test cases of a milestone, in one of three ways: with its results written inline
 * (published at once: for manual cases and small suites); with {@code upload}, which begins a run whose results come as a
 * file over HTTP; or with {@code ingestId}, which reads that file and publishes the run. A run key, when given, names the run: the same key with the same results (or the same file)
 * answers the run again, and with other results is refused.
 */
public record TestResultsCommand(@Nullable String operationKey, String projectId, @Nullable String milestoneId,
        @Nullable String milestone, @Nullable String runKey, @Nullable String environment,
        @Nullable List<@Nullable ResultInput> results, @Nullable UploadInput upload, @Nullable String ingestId,
        String reason) implements WriteCommand {

    /** Inline results only. */
    public static TestResultsCommand of(@Nullable String operationKey, String projectId, @Nullable String milestoneId,
            @Nullable String milestone, @Nullable String runKey, @Nullable String environment,
            @Nullable List<@Nullable ResultInput> results, String reason) {
        return new TestResultsCommand(operationKey, projectId, milestoneId, milestone, runKey, environment, results, null, null, reason);
    }

    /**
     * The file that is to bring the results: its size in bytes, its SHA-256 and its format ({@code JUNIT_XML} or
     * {@code TEST_NDJSON}).
     */
    public record UploadInput(@Nullable Long size, @Nullable String sha256, @Nullable String format) {
    }

    /**
     * One result: the number of the case, {@code PASS}, {@code FAIL}, {@code ERROR} or {@code SKIP}, whether it passed only on a
     * retry, how many attempts it took, how long it ran, a message, and the parts when the test gave several results.
     */
    public record ResultInput(@Nullable String caseId, @Nullable String outcome, @Nullable Boolean flaky,
            @Nullable Integer attempts, @Nullable Long durationMs, @Nullable String message,
            @Nullable List<@Nullable PartInput> parts) {
    }

    /** The result of one set of parameter values ({@code name}) in one environment ({@code variant}), either of them or both. */
    public record PartInput(@Nullable String variant, @Nullable String name, @Nullable String outcome,
            @Nullable Boolean flaky, @Nullable Long durationMs, @Nullable String message) {
    }
}
