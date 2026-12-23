// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Moves an issue, specification, task, or milestone criterion to another state. {@code verificationWaivedReason} completes an
 * issue or task without a passing verification record in a project that requires one (see {@link VerificationGate}), and
 * {@code testsWaivedReason} without a met test scope in a project whose test gate is on (see {@link TestGate}).
 */
public record TransitionCommand(String operationKey, @Nullable String entity, @Nullable String id,
        @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason, @Nullable String evidenceUri,
        @Nullable String evidenceSha256, @Nullable String mergedInto, @Nullable String attachmentId,
        @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
        @Nullable String rulesWaivedReason) implements WriteCommand {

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
