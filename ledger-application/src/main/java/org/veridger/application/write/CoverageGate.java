// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.RecordChecks;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;

/**
 * The coverage gate of a project ({@code coverage_gate}): while it is on, an issue is resolved and a specification or a task
 * completed only when, in each milestone that holds it, its test cases check it ({@link RecordChecks}). A completion with a
 * reason why the work has no test case counts as waived, as the coverage shows it; where the test gate is on too, it takes such a
 * reason only from the owner while a case is unmet.
 */
@Component
@RequiredArgsConstructor
class CoverageGate {

    private final ProjectAttributeService attributes;
    private final MilestoneRepository milestones;
    private final RecordChecks checks;

    /** Refuses the completion of the record unless it is checked in each of its milestones, or waived. */
    void requireCovered(HistoryEntity entity, String id, ProjectId project, @Nullable String waiverReason) {
        if (!attributes.of(project.value()).coverageGate() || waiverReason != null) {
            return;
        }
        for (MilestoneRepository.Stored milestone : milestones.milestonesForItem(project.value(), entity, id)) {
            RecordChecks.Row row = checks.standing(project.value(), milestone.id(), entity, id);
            if (!RecordChecks.passes(row.standing())) {
                throw new TransitionException(TransitionCode.COVERAGE_INCOMPLETE,
                        List.of(entity.token(), id, milestone.name(), row.standing().name(),
                                Integer.toString(row.itemsWithoutCase()), Integer.toString(row.droppedItems())),
                        Map.of("target", List.of(entity.token(), id), "milestone", List.of(milestone.id()),
                                "standing", List.of(row.standing().name())));
            }
        }
    }
}
