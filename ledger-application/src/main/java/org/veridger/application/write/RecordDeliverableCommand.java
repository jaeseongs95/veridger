// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Records a deliverable produced for an issue, specification, or task, or amends check evidence on an existing
 * deliverable. New deliverables require a finalized attachment bundle owned by the recording author. With {@code markDone},
 * {@code testsWaivedReason} says why work that has no test case is complete without one ({@link TestGate}).
 * {@code expectedVersion} is the version of the target that the author read. A call that amends a deliverable or gives
 * {@code markDone} needs it, because it writes over what others may have changed since; one that only adds a deliverable does not.
 */
public record RecordDeliverableCommand(@Nullable String operationKey, String targetEntity, String targetId, String kind,
        @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
        @Nullable String checkRef,
        @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
        @Nullable String attachmentId, @Nullable String testsWaivedReason, @Nullable Long expectedVersion)
        implements WriteCommand {

    public static RecordDeliverableCommand of(@Nullable String operationKey, String targetEntity, String targetId,
            String kind,
            @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
            @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
            @Nullable String attachmentId) {
        return new RecordDeliverableCommand(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, attachmentId, null, null);
    }

    public static RecordDeliverableCommand of(@Nullable String operationKey, String targetEntity, String targetId,
            String kind,
            @Nullable String deliverableRef, @Nullable String reason, @Nullable String location, String summary,
            @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone) {
        return RecordDeliverableCommand.of(operationKey, targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef,
                checkResult, checkedAt, markDone, null);
    }
}
