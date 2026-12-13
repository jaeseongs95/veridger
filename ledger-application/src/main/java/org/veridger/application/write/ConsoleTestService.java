// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.ConsoleTestCaseOperation.ManualCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.ManualCaseResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Console mutations for test cases, held test plan revisions, and test case waivers. Decisions on held revisions and
 * waivers go through {@link TestReviewOperation#runAsConsole} (reviewer channel); manual case addition goes through
 * {@link ConsoleTestCaseOperation} under the Tier-1 lock of the project.
 */
@Service
@Transactional
public class ConsoleTestService {

    private final TestReviewOperation review;
    private final ConsoleTestCaseOperation manualCases;

    public ConsoleTestService(TestReviewOperation review, ConsoleTestCaseOperation manualCases) {
        this.review = review;
        this.manualCases = manualCases;
    }

    /** Publishes or abandons a held test plan revision as the signed-in owner (reviewer channel). */
    public TransitionResult decidePlan(OwnerIdentity owner, String operationKey, String revId, String decision,
            Long expectedVersion, String reason) {
        Objects.requireNonNull(owner);
        requireDecisionInputs(decision, reason);
        String key = keyOf(operationKey);
        return review.runAsConsole(new TransitionCommand(key, TestReviewOperation.PLAN, revId, expectedVersion,
                decision, reason, ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null, null));
    }

    /** Approves or rejects a requested test case waiver as the signed-in owner (reviewer channel). */
    public TransitionResult decideWaiver(OwnerIdentity owner, String operationKey, String waiverId, String decision,
            Long expectedVersion, String reason) {
        Objects.requireNonNull(owner);
        requireDecisionInputs(decision, reason);
        String key = keyOf(operationKey);
        return review.runAsConsole(new TransitionCommand(key, TestReviewOperation.WAIVER, waiverId, expectedVersion,
                decision, reason, ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null, null));
    }

    /** Adds a manual test case to a project's catalog (and optionally to an active milestone's plan). */
    public ManualCaseResult addManualCase(OwnerIdentity owner, ManualCaseCommand command) {
        return manualCases.add(owner, command);
    }

    private static void requireDecisionInputs(String decision, String reason) {
        if (decision == null || decision.isBlank()) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (reason == null || reason.isBlank()) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
    }

    private static String keyOf(String operationKey) {
        return operationKey == null || operationKey.isBlank() ? UUID.randomUUID().toString() : operationKey;
    }
}
