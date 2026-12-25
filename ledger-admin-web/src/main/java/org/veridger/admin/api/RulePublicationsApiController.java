// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.domain.value.OwnerIdentity;

/** The publication of the drafts of a rule set, shared or of a project, as JSON: what {@code rules-publish} does. */
@RestController
@RequiredArgsConstructor
public class RulePublicationsApiController {

    /**
     * What is published and why: {@code expectedDraftRev} is the {@code draftRev} of the preview that the caller read, and
     * {@code confirm} repeats the code of a set that applies to every project.
     */
    public record Publication(@Nullable Long expectedDraftRev, @Nullable String reason, @Nullable String confirm) {
    }

    private final WorkRulePublishService publications;

    /** What {@code rules-publish --dry-run} shows, with the {@code draftRev} that the publication asks for. */
    @GetMapping("/api/rule-sets/{setCode}/publications/preview")
    PublishPreview preview(@PathVariable("setCode") String setCode) {
        return publications.previewPublish(setCode);
    }

    /** As on the console, publishing a set of every project spends a re-authentication of the owner. */
    @PostMapping("/api/rule-sets/{setCode}/publications")
    @ResponseStatus(HttpStatus.CREATED)
    PublishResult publish(@PathVariable("setCode") String setCode, @RequestBody Publication request, OwnerIdentity actor,
            StepUpState stepUp) {
        return publications.publishConfirmed(setCode, request.reason(), request.expectedDraftRev(), request.confirm(), stepUp,
                actor);
    }
}
