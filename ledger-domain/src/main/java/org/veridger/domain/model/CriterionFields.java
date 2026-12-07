// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/**
 * Editable fields of a milestone criterion. The milestone is named by its name, by its id ({@code milestone_id}), or by both,
 * which must then name the same milestone.
 */
public record CriterionFields(Patch<ProjectId> projectId, Patch<String> milestone, Patch<String> milestoneId,
        Patch<String> goalLabel, Patch<String> code, Patch<String> criterionText) implements EntityFields {

    public static CriterionFields of(Patch<String> projectId, Patch<String> milestone, Patch<String> milestoneId,
            Patch<String> goalLabel, Patch<String> code, Patch<String> criterionText) {
        return new CriterionFields(projectId.map(ProjectId::of), milestone.map(TextRule.MILESTONE_NAME::required),
                milestoneId.map(MilestoneIds::required), goalLabel.map(TextRule.GOAL_LABEL::optional),
                code.map(TextRule.CRITERION_CODE::required), criterionText.map(TextRule.CRITERION_TEXT::givenOrEmpty));
    }

    /** Whether the milestone is named, by name or by id. */
    public boolean milestoneMentioned() {
        return milestone.mentioned() || milestoneId.mentioned();
    }

    @Override
    public HistoryEntity entity() {
        return HistoryEntity.CRITERION;
    }

    @Override
    public CriterionFields requireCreatable() {
        EntityFields.requireValue("project_id", projectId);
        if (!milestoneId.mentioned()) {
            EntityFields.requireValue("milestone", milestone);
        }
        EntityFields.requireValue("code", code);
        EntityFields.requireValue("criterion_text", criterionText);
        return this;
    }

    @Override
    public CriterionFields requireEditable() {
        EntityFields.requireAnyMentioned(projectId, milestone, milestoneId, goalLabel, code, criterionText);
        return this;
    }
}
