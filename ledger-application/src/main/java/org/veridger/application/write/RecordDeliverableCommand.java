// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Records a deliverable produced for an issue, specification, or task, or amends check evidence on an existing
 * deliverable. New deliverables require a finalized attachment bundle owned by the recording author. With {@code markDone},
 * {@code verificationWaivedReason} and {@code testsWaivedReason} waive the two gates of the completion as a transition does.
 */
public record RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
        @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
        @Nullable String checkRef,
        @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
        @Nullable String attachmentId, @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
        @Nullable String rulesWaivedReason)
        implements WriteCommand {

    public RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
            @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
            @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
            @Nullable String attachmentId, @Nullable String verificationWaivedReason,
            @Nullable String testsWaivedReason) {
        this(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, attachmentId, verificationWaivedReason, testsWaivedReason, null);
    }

    public RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
            @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
            @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
            @Nullable String attachmentId, @Nullable String verificationWaivedReason) {
        this(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, attachmentId, verificationWaivedReason, null, null);
    }

    public RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
            @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
            @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
            @Nullable String attachmentId) {
        this(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, attachmentId, null);
    }

    public RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
            @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
            @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone) {
        this(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, null);
    }
}
