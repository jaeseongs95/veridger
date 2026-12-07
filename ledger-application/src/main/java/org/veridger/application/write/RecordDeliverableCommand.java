// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

/**
 * Records a deliverable produced for an issue, specification, or task, or amends check evidence on an existing
 * deliverable. New deliverables require a finalized attachment bundle owned by the recording author.
 */
public record RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
        String deliverableRef, String reason, String location, String summary, String checkRef, String checkResult,
        String checkedAt, Boolean markDone, String attachmentId, String verificationWaivedReason) implements WriteCommand {

    public RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
            String deliverableRef, String reason, String location, String summary, String checkRef,
            String checkResult, String checkedAt, Boolean markDone, String attachmentId) {
        this(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, attachmentId, null);
    }

    public RecordDeliverableCommand(String operationKey, String targetEntity, String targetId, String kind,
            String deliverableRef, String reason, String location, String summary, String checkRef,
            String checkResult, String checkedAt, Boolean markDone) {
        this(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, null);
    }
}
