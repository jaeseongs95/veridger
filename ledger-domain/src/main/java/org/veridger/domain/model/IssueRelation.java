// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.InsertOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * A relation between two distinct issues ({@code issue_relation}). Canonical relations sort {@code a < b};
 * directed relations preserve the caller order {@code (a, b)}.
 */
@Table("issue_relation")
public record IssueRelation(IssueId a, IssueId b, @Column("kind") CodeValue relation,
        @CreatedBy @InsertOnlyProperty @Nullable ActorId createdBy) implements Link, SelfConsistent {

    public IssueRelation {
        Objects.requireNonNull(a);
        Objects.requireNonNull(b);
        Objects.requireNonNull(relation);
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(Objects.equals(a, b), "b", ValidationReason.MUST_DIFFER_FROM, "a")
                .list();
    }

    public static IssueRelation between(IssueId a, IssueId b, CodeValue relation, CodeDirection direction,
            @Nullable ActorId createdBy) {
        Pair pair = Pair.of(a, b, direction);
        return new IssueRelation(pair.first(), pair.second(), relation, createdBy);
    }

    public static IssueRelation between(IssueId a, IssueId b, CodeValue relation, CodeDirection direction) {
        return between(a, b, relation, direction, null);
    }

    public LinkKind kind() {
        return LinkKind.RELATION;
    }

    @Override
    public HistoryEntity historyEntity() {
        return HistoryEntity.ISSUE_RELATION;
    }

    /** The ordered ends of an issue relation under a {@link CodeDirection}. */
    public record Pair(IssueId first, IssueId second) {
        public Pair {
            Objects.requireNonNull(first);
            Objects.requireNonNull(second);
        }

        public static Pair of(IssueId x, IssueId y, CodeDirection direction) {
            Objects.requireNonNull(direction);
            if (direction == CodeDirection.CANONICAL && x.value().compareTo(y.value()) > 0) {
                return new Pair(y, x);
            }
            return new Pair(x, y);
        }
    }
}
