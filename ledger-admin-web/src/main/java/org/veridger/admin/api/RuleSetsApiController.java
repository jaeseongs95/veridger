// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.value.OwnerIdentity;

/** The shared work-rule sets as JSON: what {@code rule-set list}, {@code add}, {@code rename}, {@code retire} and {@code all-projects} do. */
@RestController
@RequiredArgsConstructor
public class RuleSetsApiController {

    public record RuleSetList(List<RuleSetView> ruleSets) {
    }

    public record NewRuleSet(@Nullable String setCode, @Nullable String name) {
    }

    /** A new name for the set that still has the name {@code expectedName}, which the caller read. */
    public record Rename(@Nullable String name, @Nullable String expectedName) {
    }

    /** Whether the set applies to every project; {@code confirm} repeats the code of the set. */
    public record AllProjects(@Nullable Boolean allProjects, @Nullable String reason, @Nullable String confirm) {
    }

    /** The projects whose rules changed, with their new revision; none when the set has published nothing or had the value. */
    public record AffectedProjects(String setCode, List<AffectedProjectRev> affectedProjects) {
    }

    private final WorkRuleReadService rules;
    private final WorkRuleSetService sets;

    @GetMapping("/api/rule-sets")
    RuleSetList list() {
        return new RuleSetList(rules.listSharedSets());
    }

    @PostMapping("/api/rule-sets")
    @ResponseStatus(HttpStatus.CREATED)
    RuleSetView add(@RequestBody NewRuleSet request, OwnerIdentity actor) {
        return sets.addSharedSet(request.setCode(), request.name(), actor);
    }

    @PutMapping("/api/rule-sets/{setCode}/name")
    RuleSetView rename(@PathVariable("setCode") String setCode, @RequestBody Rename request, OwnerIdentity actor) {
        return sets.renameSharedSetFrom(setCode, request.expectedName(), request.name(), actor);
    }

    @PostMapping("/api/rule-sets/{setCode}/retire")
    RuleSetView retire(@PathVariable("setCode") String setCode, OwnerIdentity actor) {
        return sets.retireSharedSet(setCode, actor);
    }

    /** As on the console, a change for every project spends a re-authentication of the owner. */
    @PutMapping("/api/rule-sets/{setCode}/all-projects")
    AffectedProjects allProjects(@PathVariable("setCode") String setCode, @RequestBody AllProjects request,
            OwnerIdentity actor, StepUpState stepUp) {
        return new AffectedProjects(setCode, sets.setAllProjectsConfirmed(setCode, request.allProjects(), request.reason(),
                request.confirm(), stepUp, actor));
    }
}
