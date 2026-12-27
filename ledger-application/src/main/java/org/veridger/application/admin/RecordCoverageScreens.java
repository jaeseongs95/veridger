// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.write.TestMilestones;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * The coverage screen of the console: how far the records of a milestone, or the records of a project outside milestones, are
 * checked by their test cases. Every count opens the list of the records it counts, from the same reading, so the two agree.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class RecordCoverageScreens {

    /** The project, the milestone (none: the records outside milestones), and the kind and standing the list is narrowed to. */
    public record CoverageRequest(@Nullable String project, @Nullable String milestone, @Nullable String kind,
            @Nullable String standing, boolean withoutRegression) {
    }

    private final ChoiceLists choices;
    private final RecordChecks checks;
    private final TestMilestones milestones;

    /** The page of the coverage. */
    public PageModel coverage(CoverageRequest request) {
        ChoiceLists.ProjectChoice choice = choices.project(request.project());
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        String project = choice.selected();
        String milestone = VisibleText.text("milestone", request.milestone(), false, true);
        model.put("milestone", milestone);
        model.put("milestones", project == null ? List.of() : choices.milestoneNames(project));
        HistoryEntity kind = VisibleText.token(request.kind()).isEmpty() ? null
                : Tokens.parse("kind", request.kind(), HistoryEntity.values());
        RecordChecks.Standing standing = VisibleText.token(request.standing()).isEmpty() ? null
                : Tokens.parseName("standing", request.standing(), RecordChecks.Standing.values());
        model.put("kind", kind == null ? null : kind.token());
        model.put("standing", standing == null ? null : standing.name());
        model.put("withoutRegression", request.withoutRegression());
        RecordChecks.Coverage coverage = project == null ? null : milestone == null ? checks.project(project)
                : checks.milestone(project, milestones.milestone(project, null, milestone).id());
        model.put("coverage", coverage);
        model.put("standings", List.of(RecordChecks.Standing.values()));
        model.put("rows", coverage == null ? List.of() : coverage.kinds().stream().filter(k -> kind == null || k.kind() == kind)
                .flatMap(k -> k.rows().stream()).filter(r -> standing == null || r.standing() == standing)
                .filter(r -> !request.withoutRegression() || Boolean.FALSE.equals(r.regression())).toList());
        return PageModel.of(model);
    }
}
