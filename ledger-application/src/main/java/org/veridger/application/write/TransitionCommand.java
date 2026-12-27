// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Moves an issue, specification, or task to another state. {@code testsWaivedReason} says why an issue or
 * task without a test case is complete ({@link TestGate}). The owner at the admin console can also complete one whose cases are
 * not met, one without a passing verification record ({@code verificationWaivedReason}, {@link VerificationGate}) and one whose
 * required work rules were not checked ({@code rulesWaivedReason}, {@link WorkRuleCheckGate}); from anyone else these are refused.
 * {@code casesToReturn} names the test cases that a reviewer who returns the work asks back ({@link CaseDemands}), and
 * {@code itemsToReturn} the items of the text of a specification or a task that its text lost ({@link ItemChecks}).
 */
public record TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
        @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
        @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId,
        @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
        @Nullable String rulesWaivedReason, @Nullable List<@Nullable String> casesToReturn,
        @Nullable List<@Nullable String> itemsToReturn) implements WriteCommand {

    public TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
            @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId,
            @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
            @Nullable String rulesWaivedReason, @Nullable List<@Nullable String> casesToReturn) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                verificationWaivedReason, testsWaivedReason, rulesWaivedReason, casesToReturn, null);
    }

    public TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
            @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId,
            @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
            @Nullable String rulesWaivedReason) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                verificationWaivedReason, testsWaivedReason, rulesWaivedReason, null);
    }

    public TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
            @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId,
            @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                verificationWaivedReason, testsWaivedReason, null);
    }

    public TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
            @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId,
            @Nullable String verificationWaivedReason) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                verificationWaivedReason, null, null);
    }

    public TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
            @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                null);
    }

    public TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
            @Nullable String evidenceSha256, @Nullable String mergedInto) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, null);
    }
}
