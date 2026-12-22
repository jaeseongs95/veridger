// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;

/**
 * Editable fields of a domain-neutral specification ({@code spec}).
 */
public record SpecFields(Patch<ProjectId> projectId, Patch<SpecId> parentId, Patch<String> title,
        Patch<String> summary, Patch<String> acceptanceCriteria, Patch<String> priority, Patch<AuthorId> ownerActorId,
        Patch<String> originRef, Patch<String> originQuote) implements EntityFields {

    public static SpecFields of(Patch<String> projectId, Patch<String> parentId, Patch<String> title,
            Patch<String> summary, Patch<String> acceptanceCriteria, Patch<String> priority, Patch<String> ownerActorId,
            Patch<String> originRef, Patch<String> originQuote) {
        return new SpecFields(projectId.map(ProjectId::of), parentId.map(SpecFields::specId),
                title.map(TextRule.TITLE::required), summary.map(TextRule.SUMMARY::givenOrEmpty),
                acceptanceCriteria.map(TextRule.ACCEPTANCE_CRITERIA::givenOrEmpty),
                priority.map(TextRule.PRIORITY::optional), ownerActorId.map(IssueFields::author),
                originRef.map(TextRule.ORIGIN_REF::optional), originQuote.map(TextRule.ORIGIN_QUOTE::optional));
    }

    private static @Nullable SpecId specId(@Nullable String raw) {
        return VisibleText.hasVisibleGlyph(raw) ? SpecId.of(raw) : null;
    }

    @Override
    public HistoryEntity entity() {
        return HistoryEntity.SPEC;
    }

    @Override
    public SpecFields requireCreatable() {
        EntityFields.requireValue("project_id", projectId);
        EntityFields.requireValue("title", title);
        return this;
    }

    @Override
    public SpecFields requireEditable() {
        EntityFields.requireAnyMentioned(projectId, parentId, title, summary, acceptanceCriteria, priority,
                ownerActorId, originRef, originQuote);
        return this;
    }
}
