// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.function.LongConsumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;

/** The waiver rows of completions that the test gate or the coverage gate let through for a reason. */
@Component
@RequiredArgsConstructor
class CompletionWaivers {

    private final TestCompletionWaiverRepository waivers;
    private final Clock clock;

    /**
     * Records the waiver of a completion with the counts it was decided on and the milestones it waived, once its history row is
     * known: at once for a single write, after the history of the batch is written for a batch (the waiver row refers to the
     * history row).
     */
    void record(WriteContext ctx, long historyId, HistoryEntity entity, String id, ProjectId project, String toState,
            String reason, @Nullable String milestoneId, TestTally t, Collection<String> waivedMilestones) {
        Instant now = clock.instant();
        String by = ctx.author().value();
        DeliverableTarget kind = DeliverableTarget.of(entity);
        LongConsumer write = realId -> {
            waivers.insert(new TestCompletionWaiverRepository.Waiver(realId, project.value(), kind, id, toState, milestoneId,
                    t.members(), t.notRun(), t.failed(), t.errored(), t.skipped(), t.unstable(), reason, by, now));
            waivers.insertMilestones(realId, project.value(), waivedMilestones);
        };
        BatchBuffer batch = ctx.batch();
        if (batch != null) {
            batch.afterHistory(historyId, write);
        } else {
            write.accept(historyId);
        }
    }
}
