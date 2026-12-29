// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;

/** Runs one operation of a batch with the operation of its single tool. */
@Component
@RequiredArgsConstructor
class BatchOperations {

    private final SaveOperation save;
    private final TransitionOperation transition;
    private final RecordDeliverableOperation recordDeliverable;
    private final RecordCaseOperation recordCase;
    private final LinkOperation link;
    private final CorrectOperation correct;
    private final MilestoneBatchOperation milestone;
    private final RecordVerificationOperation recordVerification;
    private final BatchTestOperations tests;

    /**
     * @param id    the key of the operation, which the key of the batch gives
     * @param batch the locks and the waiting rows of the batch, or none when a batch that was written before is answered again
     */
    WriteResult run(AuthorId author, @Nullable String actor, String boundKey, BatchOpInput op, String id,
            @Nullable BatchBuffer batch) {
        return switch (op) {
            case BatchOpInput.Save s -> save.run(actor, boundKey, Channel.AUTHOR,
                    new SaveCommand(id, s.entity(), s.id(), s.expectedVersion(), s.fields(), s.reason(),
                            s.milestone(), s.milestoneId()), batch);
            case BatchOpInput.Transition t -> transition.run(actor, boundKey, Channel.AUTHOR,
                    new TransitionCommand(id, t.entity(), t.id(), t.expectedVersion(), t.to(), t.reason(),
                            t.evidenceUri(), t.evidenceSha256(), t.mergedInto(), t.attachmentId(),
                            null, t.testsWaivedReason(), null, null, null), batch);
            case BatchOpInput.RecordDeliverable d -> recordDeliverable.run(actor, boundKey, Channel.AUTHOR,
                    new RecordDeliverableCommand(id, d.targetEntity(), d.targetId(), d.kind(), d.deliverableRef(),
                            d.reason(), d.location(), d.summary(), d.checkRef(), d.checkResult(), d.checkedAt(),
                            d.markDone(), d.attachmentId(), d.testsWaivedReason(), d.expectedVersion()), batch);
            case BatchOpInput.RecordCase c -> recordCase.run(actor, boundKey, Channel.AUTHOR,
                    new RecordCaseCommand(id, c.issueId(), c.observation(), c.reason(), c.evidence(),
                            c.sourceQuote(), c.observedAt(), c.attachmentId()), batch);
            case BatchOpInput.Link l -> link.run(actor, boundKey, Channel.AUTHOR,
                    new LinkCommand(id, l.kind(), l.a(), l.b(), l.reason(), l.remove()), batch);
            case BatchOpInput.Correct c -> correct.run(actor, boundKey, Channel.AUTHOR,
                    new CorrectCommand(id, c.historyId(), c.reason(), c.attachmentId(), null), batch);
            case BatchOpInput.Milestone m -> milestone.run(author, m, OperationKey.parse(id), batch);
            case BatchOpInput.RecordVerification v -> recordVerification.run(actor, boundKey, Channel.AUTHOR,
                    new RecordVerificationCommand(id, v.projectId(), v.targets(), v.methodSummary(), v.items(), v.result(),
                            v.reason(), v.performedAt(), v.environment(), v.attachmentIds()), batch);
            case BatchOpInput.TestLink t -> tests.testLink(actor, boundKey, t, id, batch);
            case BatchOpInput.TestTag t -> tests.testTag(actor, boundKey, t, id, batch);
            case BatchOpInput.Purpose p -> tests.purpose(actor, boundKey, p, id, batch);
            case BatchOpInput.TestCaseSave tc -> tests.testCaseSave(actor, boundKey, tc, id, batch);
        };
    }
}
