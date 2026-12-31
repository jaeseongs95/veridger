// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.RecordChecks;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;

/**
 * The coverage gate of a project ({@code coverage_gate}): while it is on, an issue is resolved and a specification or a task
 * completed only when, in each milestone that holds it, its test cases check it ({@link RecordChecks}). As at the test gate, the
 * reason why work has no test case ({@code tests_waived_reason}) lets a record that has no link to a case through; one that is
 * linked, also only by a rule, and is not checked yet only the owner lets through at the admin console, for a reason too. A
 * record let through for a reason keeps it as a waiver of its completion with the counts it was decided on
 * ({@link CompletionWaivers}), so the coverage shows it as waived.
 *
 * <p>A completion pins the test summaries of the milestones it reads ({@link #pin}) before any gate reads a standing, so a
 * publication or a change of links in one of them cannot slip between the reading and the completion.
 */
@Component
@RequiredArgsConstructor
class CoverageGate {

    private final ProjectAttributeService attributes;
    private final MilestoneRepository milestones;
    private final RecordChecks checks;
    private final TestScopeRepository scopes;
    private final TestMilestonePin milestonePin;

    /**
     * A record let through for a reason: the milestones that did not check it, the first of them first, and the counts of its
     * cases in that first one.
     */
    record Waived(List<String> milestoneIds, TestTally tally) {
    }

    /** A milestone of a record that does not check it, and how the record stands there. */
    record Unchecked(MilestoneRepository.Stored milestone, RecordChecks.Row row) {
    }

    /**
     * Pins the test summaries of every milestone that holds the record and of the milestone that its test scope reads, in the order
     * of their ids ({@code LockOrder}), while the gate of its project is on. The test gate pins the milestone of the scope again,
     * which holds already.
     */
    void pin(HistoryEntity entity, String id, ProjectId project) {
        if (attributes.of(project.value()).coverageGateOff()) {
            return;
        }
        TreeSet<String> ids = new TreeSet<>();
        milestones.milestonesForItem(project.value(), entity, id).forEach(m -> ids.add(m.id()));
        if (entity == HistoryEntity.ISSUE || entity == HistoryEntity.TASK) {
            List<TestScopeRepository.Link> links = scopes.links(project.value(), new TestScopeRepository.Owner(entity.name(), id));
            String scopeMilestone = links.isEmpty() ? null : links.getFirst().milestoneId();
            if (scopeMilestone != null) {
                ids.add(scopeMilestone);
            }
        }
        ids.forEach(milestone -> milestonePin.pin(project.value(), milestone));
    }

    /** The milestones of the record that do not check it; none while the gate of its project is off. */
    List<Unchecked> unchecked(HistoryEntity entity, String id, ProjectId project) {
        return unchecked(entity, id, project, List.of());
    }

    /** As {@link #unchecked(HistoryEntity, String, ProjectId)}, counting also the items lost that are not written yet. */
    private List<Unchecked> unchecked(HistoryEntity entity, String id, ProjectId project, List<String> pendingDrops) {
        if (attributes.of(project.value()).coverageGateOff()) {
            return List.of();
        }
        return milestones.milestonesForItem(project.value(), entity, id).stream()
                .map(m -> new Unchecked(m, losing(checks.standing(project.value(), m.id(), entity, id), pendingDrops)))
                .filter(u -> !RecordChecks.passes(u.row().standing()))
                .toList();
    }

    /** The row of a record that also lost the items of {@code lost}: one whose cases check it otherwise is checked in part. */
    private static RecordChecks.Row losing(RecordChecks.Row row, List<String> lost) {
        if (lost.isEmpty()) {
            return row;
        }
        RecordChecks.Behind behind = row.behind();
        List<String> dropped = Stream.concat(behind.droppedItems().stream(), lost.stream()).toList();
        return new RecordChecks.Row(row.kind(), row.id(), row.title(), row.state(),
                RecordChecks.passes(row.standing()) ? RecordChecks.Standing.PARTIAL : row.standing(),
                new RecordChecks.Behind(behind.cases(), behind.casesLeftOut(), behind.returnedResults(),
                        behind.itemsWithoutCase(), behind.recheck(), dropped),
                row.regression(), row.waiverReason());
    }

    /**
     * Refuses the completion of the record unless it is checked in each of its milestones, or waived; answers what a reason let
     * through, or null when nothing was.
     */
    @Nullable Waived waiverOf(WriteContext ctx, HistoryEntity entity, String id, ProjectId project, @Nullable String reason) {
        BatchBuffer batch = ctx.batch();
        List<Unchecked> unchecked = unchecked(entity, id, project, batch == null ? List.of()
                : batch.pendingDropTexts(new TestScopeRepository.Owner(entity.name(), id)));
        for (Unchecked u : unchecked) {
            MilestoneRepository.Stored milestone = u.milestone();
            RecordChecks.Row row = u.row();
            boolean counts = reason != null && (row.standing() == RecordChecks.Standing.NO_CASE || ctx.session().console());
            if (!counts) {
                throw new TransitionException(TransitionCode.COVERAGE_INCOMPLETE,
                        List.of(entity.token(), id, milestone.name(), RecordChecks.reason(row.standing()),
                                Integer.toString(row.itemsWithoutCase()), Integer.toString(row.droppedItems())),
                        Map.of("target", List.of(entity.token(), id), "milestone", List.of(milestone.id()),
                                "standing", List.of(row.standing().name())));
            }
        }
        if (unchecked.isEmpty()) {
            return null;
        }
        List<String> waived = unchecked.stream().map(u -> u.milestone().id()).toList();
        return new Waived(waived, TestTally.of(checks.caseStandings(project.value(), waived.getFirst(), entity, id).values()));
    }
}
