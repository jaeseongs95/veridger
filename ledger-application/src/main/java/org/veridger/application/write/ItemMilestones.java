// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.MilestoneRefs;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** The milestones of issues, specifications and tasks: the one a new record starts in, and those that a record leaves when it moves. */
@Component
@RequiredArgsConstructor
class ItemMilestones {

    private final WriteTools tools;
    private final MilestoneRepository milestones;
    private final MilestoneRefs milestoneRefs;
    private final TestCaseSpecs testCaseSpecs;
    private final TestScopeOperation testScopes;

    /** The milestone that the caller names by its id or its name; one that takes no more work is refused. */
    MilestoneService.Milestone requireOpen(String project, @Nullable String id, @Nullable String name) {
        MilestoneService.Milestone milestone = milestoneRefs.require(project, id, name);
        if (!milestone.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(milestone.name(), milestone.status().name()));
        }
        return milestone;
    }

    void link(String project, HistoryEntity entity, String id, String milestoneId) {
        milestones.linkItem(project, entity, id, milestoneId);
    }

    /**
     * Takes a specification or task that moved out of {@code project} out of the milestones there (a milestone belongs to one
     * project), with one {@code UNLINK} history row per milestone in the order of the names, in the form of an unlink by
     * {@code op=milestone}; then ends its links to test cases or its test scope there.
     */
    void leave(WriteContext ctx, ProjectId project, HistoryEntity entity, String id) {
        String left = project.value();
        List<MilestoneRepository.Stored> linked = new ArrayList<>(milestones.milestonesForItem(left, entity, id));
        linked.sort(Comparator.comparing(MilestoneRepository.Stored::name));
        for (MilestoneRepository.Stored milestone : linked) {
            if (milestones.unlinkItem(left, entity, id, milestone.id())) {
                tools.append(ctx, HistoryWriter.Entry.of(entity, id, HistoryOp.UNLINK,
                        ChangeSet.empty().with("milestone", milestone.name(), null))
                        .withProject(left).unlinking(left, entity, id, milestone.id()));
            }
        }
        if (entity == HistoryEntity.SPEC) {
            testCaseSpecs.unlinkMoved(ctx, SpecId.of(id));
        } else {
            testScopes.endMoved(ctx, TaskId.of(id));
        }
    }
}
