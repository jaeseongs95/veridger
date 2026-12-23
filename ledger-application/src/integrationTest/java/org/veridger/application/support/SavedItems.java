// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** One saved item of each kind in the project of a scenario, each at version 1, by the ids that the write code works with. */
public record SavedItems(ProjectId project, IssueId issue, SpecId spec, TaskId task, CriterionId criterion) {

    /** Saves the four items; {@code name} starts their titles and the suffix of the criterion. */
    public static SavedItems create(Scenario s, String name) {
        return new SavedItems(ProjectId.of(s.projectId()), IssueId.of(s.newIssue(name + "-issue").id()),
                SpecId.of(s.newSpec(name + "-spec").id()), TaskId.of(s.newTask(name + "-task").id()),
                CriterionId.of(s.newCriterion(name + "-1", "M1", "C1").id()));
    }
}
