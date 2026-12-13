// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

/**
 * Moves an issue, specification, task, or milestone criterion to another state. {@code verificationWaivedReason} completes an
 * issue or task without a passing verification record in a project that requires one (see {@link VerificationGate}), and
 * {@code testsWaivedReason} without a met test scope in a project whose test gate is on (see {@link TestGate}).
 */
public record TransitionCommand(String operationKey, String entity, String id, Long expectedVersion, String to,
        String reason, String evidenceUri, String evidenceSha256, String mergedInto, String attachmentId,
        String verificationWaivedReason, String testsWaivedReason, String rulesWaivedReason) implements WriteCommand {

    public TransitionCommand(String operationKey, String entity, String id, Long expectedVersion, String to,
            String reason, String evidenceUri, String evidenceSha256, String mergedInto, String attachmentId,
            String verificationWaivedReason, String testsWaivedReason) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                verificationWaivedReason, testsWaivedReason, null);
    }

    public TransitionCommand(String operationKey, String entity, String id, Long expectedVersion, String to,
            String reason, String evidenceUri, String evidenceSha256, String mergedInto, String attachmentId,
            String verificationWaivedReason) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                verificationWaivedReason, null, null);
    }

    public TransitionCommand(String operationKey, String entity, String id, Long expectedVersion, String to,
            String reason, String evidenceUri, String evidenceSha256, String mergedInto, String attachmentId) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                null);
    }

    public TransitionCommand(String operationKey, String entity, String id, Long expectedVersion, String to,
            String reason, String evidenceUri, String evidenceSha256, String mergedInto) {
        this(operationKey, entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, null);
    }
}
