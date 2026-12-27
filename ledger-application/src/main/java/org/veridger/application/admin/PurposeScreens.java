// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.write.ConsolePurposeService;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.domain.rule.PurposeAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * The purposes screen of the console: the purposes of a project with the proposals that wait for the owner, and, for a milestone,
 * where each confirmed purpose stands by its end-to-end test cases.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class PurposeScreens {

    /** The project and the milestone of the page; an absent project is the default one, an absent milestone none. */
    public record PurposeRequest(@Nullable String project, @Nullable String milestone) {
    }

    /** A decision of the owner on one purpose, with the version that the page showed. */
    public record DecisionForm(@Nullable String project, @Nullable String id, @Nullable String action, @Nullable Long version,
            @Nullable String milestone, @Nullable String operationKey) {
    }

    /** The purpose that a decision changed, and the action as the screens name it. */
    public record Decided(String id, String action) {
    }

    private final ChoiceLists choices;
    private final PurposeChecks checks;
    private final TestMilestones milestones;
    private final ConsolePurposeService decisions;

    /** The page of the purposes of a project. */
    public PageModel purposes(PurposeRequest request) {
        ChoiceLists.ProjectChoice choice = choices.project(request.project());
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        String project = choice.selected();
        String milestone = VisibleText.text("milestone", request.milestone(), false, true);
        model.put("milestone", milestone);
        model.put("milestones", project == null ? List.of() : choices.milestoneNames(project));
        List<PurposeRepository.Purpose> all = project == null ? List.of() : checks.ofProject(project);
        model.put("purposes", all);
        model.put("checks", project == null || milestone == null ? List.of()
                : checks.ofMilestone(project, milestones.milestone(project, null, milestone).id()));
        model.put("operationKey", FormOperationKey.fresh());
        return PageModel.of(model);
    }

    /** Takes the owner's decision; a refusal shows the page again. */
    @Transactional
    public Decided decide(DecisionForm form, OwnerIdentity owner, FailurePage<PageModel> failure) {
        failure.show(() -> purposes(new PurposeRequest(form.project(), form.milestone())));
        PurposeAction action = Tokens.parse("action", VisibleText.token(form.action()), PurposeAction.values());
        String id = decisions.decide(owner, form.project(), form.id(), action, form.version(),
                FormOperationKey.forForm(form.operationKey())).id();
        return new Decided(id, action.token());
    }
}
