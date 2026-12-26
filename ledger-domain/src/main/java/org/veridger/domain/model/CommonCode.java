// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;

/**
 * One entry of an extensible code list. The key (group and code) never changes and entries are never deleted;
 * an entry is retired by setting its state to INACTIVE. English text falls back to the Korean text. The direction is
 * what a relation of a RELATION_KIND code keeps of its two ends ({@link CodeDirection}); a code of another group has no
 * relation and is {@link CodeDirection#CANONICAL}, which is also what a missing direction means. The attributes
 * ({@code atrb01}–{@code atrb10}) describe the code itself; the group declares what some of them mean.
 */
public record CommonCode(CodeGroup group, CodeValue code, String nameKo, String nameEn, @Nullable String descriptionKo,
        @Nullable String descriptionEn, int sortOrder, CodeState state, CodeDirection direction, ActorId createdBy,
        CodeAttributes attributes) implements SelfConsistent {

    /** A code without attribute values. */
    public CommonCode(CodeGroup group, CodeValue code, @Nullable String nameKo, @Nullable String nameEn,
            @Nullable String descriptionKo, @Nullable String descriptionEn, int sortOrder, CodeState state,
            @Nullable CodeDirection direction, ActorId createdBy) {
        this(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, direction, createdBy,
                CodeAttributes.NONE);
    }

    public CommonCode(CodeGroup group, CodeValue code, @Nullable String nameKo, @Nullable String nameEn,
            @Nullable String descriptionKo, @Nullable String descriptionEn, int sortOrder, CodeState state,
            @Nullable CodeDirection direction, ActorId createdBy, @Nullable CodeAttributes attributes) {
        this.group = group;
        this.code = code;
        this.attributes = attributes == null ? CodeAttributes.NONE : attributes;
        this.nameKo = TextRule.CODE_NAME.required("name_ko", nameKo);
        this.nameEn = Objects.requireNonNullElse(TextRule.CODE_NAME.optional("name_en", nameEn), this.nameKo);
        this.descriptionKo = TextRule.CODE_DESCRIPTION.optional("description_ko", descriptionKo);
        String givenDescriptionEn = TextRule.CODE_DESCRIPTION.optional("description_en", descriptionEn);
        this.descriptionEn = givenDescriptionEn == null ? this.descriptionKo : givenDescriptionEn;
        this.sortOrder = sortOrder;
        this.state = state;
        this.direction = direction == null ? CodeDirection.CANONICAL : direction;
        this.createdBy = createdBy;
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(direction == CodeDirection.GIVEN && group != CodeGroup.RELATION_KIND, "direction",
                        ValidationReason.EXISTS_ONLY_FOR, CodeGroup.RELATION_KIND.name())
                // the token of a structural link is never looked up as a relation kind, so a code of that name could not be used
                .when(group == CodeGroup.RELATION_KIND && LinkKind.ofToken(code.value()) != LinkKind.RELATION, "code",
                        ValidationReason.RESERVED_LINK_TOKEN, code.value())
                .list();
    }

    public boolean active() {
        return state == CodeState.ACTIVE;
    }
}
