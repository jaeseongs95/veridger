// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.relational.core.mapping.InsertOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

/**
 * A milestone criterion (goal/gate verified as MET or NOT_MET). Table {@code milestone_criterion}. The criterion refers to its
 * milestone by the milestone id only; the name is read from the milestone, so a rename changes one milestone row.
 */
@Table("milestone_criterion")
public record Criterion(@Id CriterionId id, ProjectId projectId, String milestoneId, @Nullable String goalLabel,
        String code, @Nullable String criterionText, CriterionState state, @Version long version,
        @CreatedBy @InsertOnlyProperty @Nullable ActorId createdBy, @InsertOnlyProperty @Nullable String idKey) {

    public Criterion {
        criterionText = TextRule.emptyToNull(criterionText);
        goalLabel = TextRule.emptyToNull(goalLabel);
        idKey = id.key();
    }

    /** Verified/closed criteria (MET or NOT_MET) cannot be edited by save until reopened by a reviewer. */
    public void requireOpenForEdit() {
        if (state.verification()) {
            throw new TransitionException(TransitionCode.VERIFIED_ENTITY, List.of(id.value()));
        }
    }

    /** A new UNKNOWN criterion from complete fields linked to {@code milestoneId}. */
    public static Criterion open(CriterionId id, CriterionFields fields, String milestoneId) {
        CriterionFields f = fields.requireCreatable();
        return new Criterion(id, Objects.requireNonNull(f.projectId().orNull()), milestoneId, f.goalLabel().orNull(),
                Objects.requireNonNull(f.code().orNull()), f.criterionText().orNull(), CriterionState.UNKNOWN, 0,
                null, null);
    }

    /** The criterion with the edited fields; the milestone stays until {@link #withMilestone} names the resolved one. */
    public Criterion edited(CriterionFields f) {
        return new Criterion(id, Objects.requireNonNull(f.projectId().orElse(projectId)), milestoneId,
                f.goalLabel().orElse(goalLabel), Objects.requireNonNull(f.code().orElse(code)),
                f.criterionText().orElse(criterionText), state, version, createdBy, idKey);
    }

    public Criterion withMilestone(String resolvedMilestoneId) {
        return new Criterion(id, projectId, resolvedMilestoneId, goalLabel, code, criterionText, state, version,
                createdBy, idKey);
    }

    public Criterion transitioned(CriterionState to) {
        return new Criterion(id, projectId, milestoneId, goalLabel, code, criterionText, to, version, createdBy, idKey);
    }
}
