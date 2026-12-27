// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.RecordChecks;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;

/**
 * The coverage gate of a project ({@code coverage_gate}): while it is on, an issue is resolved and a specification or a task
 * completed only when, in each milestone that holds it, its test cases check it ({@link RecordChecks}). As at the test gate, the
 * reason why work has no test case ({@code tests_waived_reason}) lets a record that has no link to a case through; one that is
 * linked, also only by a rule, and is not checked yet only the owner lets through at the admin console, for a reason too. A record let through for a reason
 * keeps it as a waiver of its completion with the counts it was decided on, so the coverage shows it as waived.
 */
@Component
@RequiredArgsConstructor
class CoverageGate {

    private final ProjectAttributeService attributes;
    private final MilestoneRepository milestones;
    private final RecordChecks checks;
    private final TestCompletionWaiverRepository waivers;
    private final Clock clock;

    /** A record let through for a reason: the first milestone that did not check it, and the counts of its cases there. */
    record Waived(String milestoneId, TestTally tally) {
    }

    /**
     * Refuses the completion of the record unless it is checked in each of its milestones, or waived; answers what a reason let
     * through, or null when nothing was.
     */
    @Nullable Waived waiverOf(WriteContext ctx, HistoryEntity entity, String id, ProjectId project, @Nullable String reason) {
        if (!attributes.of(project.value()).coverageGate()) {
            return null;
        }
        Waived waived = null;
        for (MilestoneRepository.Stored milestone : milestones.milestonesForItem(project.value(), entity, id)) {
            RecordChecks.Row row = checks.standing(project.value(), milestone.id(), entity, id);
            if (RecordChecks.passes(row.standing())) {
                continue;
            }
            boolean counts = reason != null && (row.standing() == RecordChecks.Standing.NO_CASE || ctx.session().console());
            if (!counts) {
                throw new TransitionException(TransitionCode.COVERAGE_INCOMPLETE,
                        List.of(entity.token(), id, milestone.name(), row.standing().name(),
                                Integer.toString(row.itemsWithoutCase()), Integer.toString(row.droppedItems())),
                        Map.of("target", List.of(entity.token(), id), "milestone", List.of(milestone.id()),
                                "standing", List.of(row.standing().name())));
            }
            if (waived == null) {
                waived = new Waived(milestone.id(),
                        TestTally.of(checks.caseStandings(project.value(), milestone.id(), entity, id).values()));
            }
        }
        return waived;
    }

    /**
     * Records the waiver of a completion once its history row is known: at once for a single write, after the history of the batch
     * for a batch.
     */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String id, ProjectId project, String toState,
            String reason, Waived waived) {
        Instant now = clock.instant();
        String by = ctx.author().value();
        TestTally t = waived.tally();
        LongConsumer write = realId -> waivers.insert(new TestCompletionWaiverRepository.Waiver(realId, project.value(),
                DeliverableTarget.of(entity), id, toState, waived.milestoneId(), t.members(), t.notRun(), t.failed(), t.errored(),
                t.skipped(), t.unstable(), reason, by, now));
        BatchBuffer batch = ctx.batch();
        if (batch != null) {
            batch.afterHistory(historyId, write);
        } else {
            write.accept(historyId);
        }
    }
}
