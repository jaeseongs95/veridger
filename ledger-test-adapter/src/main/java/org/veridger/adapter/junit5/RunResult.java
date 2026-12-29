// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The result of a run after its retries, of a part, or of a whole test.
 *
 * @param flaky      whether a failure was followed by a pass of the same run
 * @param attempts   how often it was tried; 0 for a failure around the test, which is no try of it
 * @param durationMs how long the tries took in all, when it is known
 * @param message    the failure or the reason of the skip: its first line, cleaned, of a run, and the text as it stands of a file
 */
record RunResult(Outcome outcome, boolean flaky, int attempts, @Nullable Long durationMs, @Nullable String message) {

    /** The outcome of a test, a part or a run, from the least grave to the gravest one. */
    enum Outcome {
        SKIP,
        PASS,
        FAIL,
        ERROR;

        /** Whether the test did not hold: a failure or an error. */
        boolean isFailure() {
            return this == FAIL || this == ERROR;
        }
    }

    /** This result as the one of a part, whose message is shorter than the one of a whole test. */
    RunResult ofPart() {
        return message == null ? this : new RunResult(outcome, flaky, attempts, durationMs,
                ManifestText.clip(message, ManifestFormat.MAX_PART_MESSAGE_CHARS));
    }

    /** Whether this result weighs more than {@code other}: the outcome decides, then whether a pass needed a retry. */
    boolean isGraverThan(RunResult other) {
        int order = outcome.compareTo(other.outcome);
        return order > 0 || (order == 0 && flaky && !other.flaky);
    }

    /**
     * One result of several runs that are no retries of each other, so that a pass never hides a failure: the gravest failure,
     * else a pass (flaky when a run passed only on a retry), else a skip. Its message is the first one that a run with this
     * outcome has. The attempts and the durations add up.
     */
    static RunResult join(List<RunResult> runs) {
        int attempts = 0;
        Long durationMs = null;
        RunResult worst = null;
        RunResult flaky = null;
        boolean passed = false;
        String skipMessage = null;
        for (RunResult run : runs) {
            attempts = (int) Math.min(Integer.MAX_VALUE, (long) attempts + run.attempts);
            durationMs = sum(durationMs, run.durationMs);
            if (run.outcome.isFailure()) {
                worst = worst == null || run.outcome.compareTo(worst.outcome) > 0
                        || run.outcome == worst.outcome && worst.message == null ? run : worst;
            } else if (run.outcome == Outcome.PASS) {
                passed = true;
                flaky = flaky == null && run.flaky ? run : flaky;
            } else {
                skipMessage = skipMessage == null ? run.message : skipMessage;
            }
        }
        int tries = Math.max(1, attempts);
        if (worst != null) {
            return new RunResult(worst.outcome, false, tries, durationMs, worst.message);
        }
        if (flaky != null) {
            return new RunResult(Outcome.PASS, true, Math.max(2, tries), durationMs, flaky.message);
        }
        return new RunResult(passed ? Outcome.PASS : Outcome.SKIP, false, tries, durationMs, passed ? null : skipMessage);
    }

    /** The sum of two durations that are not negative, at most {@link Long#MAX_VALUE}; the other one when one is null. */
    static @Nullable Long sum(@Nullable Long first, @Nullable Long second) {
        if (first == null || second == null) {
            return first == null ? second : first;
        }
        return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
    }
}
