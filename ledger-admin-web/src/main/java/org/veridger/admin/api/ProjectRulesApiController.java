// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.ExportComparison;
import org.veridger.application.workrule.WorkRuleModels.RulesExport;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The rules of a project as JSON: its published rules as the document that {@code rules-export} writes to a file, and the shared
 * sets that apply to it ({@code rule-set link} and {@code unlink}).
 */
@RestController
@RequiredArgsConstructor
public class ProjectRulesApiController {

    /** An exported document; {@code lang} counts when its header names no language. */
    public record ExportedDocument(@Nullable String content, @Nullable String lang) {
    }

    /** The shared set to link; without {@code sortOrder} it comes after the sets that are linked. */
    public record NewLink(@Nullable String setCode, @Nullable Integer sortOrder) {
    }

    /** The new revision of the rules of the project; null when the set has published nothing, so that no rule changed. */
    public record ChangedLink(@Nullable AffectedProjectRev affectedProject) {

        static ChangedLink of(Optional<AffectedProjectRev> affected) {
            return new ChangedLink(affected.orElse(null));
        }
    }

    private final WorkRuleReadService rules;
    private final WorkRuleSetService sets;

    @GetMapping("/api/projects/{projectId}/rules/export")
    RulesExport export(@PathVariable("projectId") String projectId,
            @RequestParam(name = "lang", required = false) @Nullable String lang) {
        return rules.exportRules(projectId, lang);
    }

    /** What {@code rules-export --check} does; it changes nothing and is a POST because the document is its body. */
    @PostMapping("/api/projects/{projectId}/rules/export/check")
    ExportComparison check(@PathVariable("projectId") String projectId, @RequestBody ExportedDocument request) {
        return rules.compareExport(projectId, request.content(), request.lang());
    }

    @PostMapping("/api/projects/{projectId}/rule-sets")
    @ResponseStatus(HttpStatus.CREATED)
    ChangedLink link(@PathVariable("projectId") String projectId, @RequestBody NewLink request, OwnerIdentity actor) {
        return ChangedLink.of(sets.linkSharedSet(projectId, request.setCode(), request.sortOrder(), actor));
    }

    @DeleteMapping("/api/projects/{projectId}/rule-sets/{setCode}")
    ChangedLink unlink(@PathVariable("projectId") String projectId, @PathVariable("setCode") String setCode,
            OwnerIdentity actor) {
        return ChangedLink.of(sets.unlinkSharedSet(projectId, setCode, actor));
    }
}
