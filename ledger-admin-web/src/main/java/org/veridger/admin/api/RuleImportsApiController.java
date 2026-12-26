// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.ImportedDrafts;
import org.veridger.domain.value.OwnerIdentity;

/** The import of a Markdown document as drafts of a rule set, as JSON: what {@code rules-import} does with a file. */
@RestController
@RequiredArgsConstructor
public class RuleImportsApiController {

    /** The Markdown document to look at. */
    public record ImportPreview(@Nullable String content) {
    }

    /** The Markdown document and the {@code draftRev} of the drafts that the caller read. */
    public record RuleImport(@Nullable String content, @Nullable Long expectedDraftRev) {
    }

    private final WorkRuleDraftService drafts;

    /** What {@code rules-import --dry-run} shows, with the {@code draftRev} that the import asks for. */
    @PostMapping("/api/rule-sets/{setCode}/imports/preview")
    ImportedDrafts preview(@PathVariable("setCode") String setCode, @RequestBody ImportPreview request) {
        return drafts.previewImport(setCode, request.content());
    }

    @PostMapping("/api/rule-sets/{setCode}/imports")
    @ResponseStatus(HttpStatus.CREATED)
    ImportedDrafts add(@PathVariable("setCode") String setCode, @RequestBody RuleImport request, OwnerIdentity actor) {
        return drafts.importMarkdown(setCode, request.content(), request.expectedDraftRev(), actor);
    }
}
