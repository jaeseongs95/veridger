// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.domain.model.Issue;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Common-code rules for issue and deliverable columns, checked in Java inside the write transaction. */
@Component
public class CodeRules {

    private final CommonCodeRepository codes;

    public CodeRules(CommonCodeRepository codes) {
        this.codes = codes;
    }

    /**
     * Checks category and severity of an issue about to be written. {@code ISSUE_SEVERITY} is always-active, so an
     * issue holding a retired severity requires an active one on edit; {@code ISSUE_CATEGORY} allows keeping an
     * existing retired category on unrelated edits.
     */
    public void checkIssue(@Nullable Issue current, @Nullable CodeValue category, @Nullable CodeValue severity) {
        codes.catalog(CodeGroup.ISSUE_CATEGORY).check("issue.category", category,
                current == null ? null : current.category());
        codes.catalog(CodeGroup.ISSUE_SEVERITY).check("issue.severity", severity,
                current == null ? null : current.severity());
    }

    /** Checks that {@code kind} is an active {@code DELIVERABLE_KIND} code. */
    public void checkDeliverableKind(CodeValue kind) {
        codes.catalog(CodeGroup.DELIVERABLE_KIND).check("deliverable.kind", kind, null);
    }
}
