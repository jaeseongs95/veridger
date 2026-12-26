// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.RunResult.Outcome;

/**
 * Collects the attempts of one run: the same test with the same values, tried again. A pass at the end after a failure is a flaky
 * pass; a failure that no later pass follows makes the gravest attempt count, also when an earlier one passed. The message is one of
 * an attempt with the outcome that counts, so an error never carries the reason of a skip. The reader of JUnit XML on the server
 * folds by the same rule, and the shared contract vectors hold both to it.
 */
final class AttemptFold {

    private int attempts;
    private boolean passed;
    private boolean lastPassed;
    private boolean failed;
    private @Nullable String failMessage;
    private @Nullable Outcome worst;
    private @Nullable String worstMessage;
    private @Nullable Long durationMs;

    /** Adds one try of the test; the message is any text that the test gave. */
    void addAttempt(Outcome outcome, @Nullable Long attemptDurationMs, @Nullable String rawMessage) {
        attempts = Math.min(ManifestFormat.MAX_ATTEMPTS, attempts + 1);
        durationMs = RunResult.sum(durationMs, attemptDurationMs);
        addOutcome(outcome, rawMessage);
    }

    /** Adds what happened around the test, such as a set-up that failed: it says something of the run, but is no try of it. */
    void addOutcome(Outcome outcome, @Nullable String rawMessage) {
        String message = ManifestFormat.sanitizeMessage(rawMessage);
        lastPassed = outcome == Outcome.PASS;
        if (lastPassed) {
            passed = true;
            return;
        }
        if (outcome.isFailure()) {
            failed = true;
            failMessage = failMessage == null ? message : failMessage;
        }
        if (worst == null || outcome.compareTo(worst) > 0) {
            worst = outcome;
            worstMessage = message;
        } else if (outcome == worst && worstMessage == null) {
            worstMessage = message;
        }
    }

    RunResult result() {
        if (lastPassed || passed && !failed) {
            return new RunResult(Outcome.PASS, failed, attempts, durationMs, failed ? failMessage : null);
        }
        return new RunResult(worst == null ? Outcome.SKIP : worst, false, attempts, durationMs, worstMessage);
    }
}
