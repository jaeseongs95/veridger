// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/**
 * An architecture decision record ({@code adr}): the title, the four parts of its text (context, decision, alternatives,
 * consequences), its status and the time it was decided (the server time of the move to accepted or rejected). A record
 * that is superseded names the record that replaced it ({@code supersededBy}); the records it replaced are read from the
 * rows that name it, so the link of both ends is stored once.
 */
public record Adr(AdrId id, ProjectId projectId, String title, AdrStatus status, @Nullable String context,
        @Nullable String decision, @Nullable String alternatives, @Nullable String consequences,
        @Nullable Instant decidedAt, @Nullable AdrId supersededBy, @Nullable String ownerActorId,
        @Nullable String originRef, long version, Instant createdAt, Instant updatedAt, String createdBy) implements SelfConsistent {

    public Adr {
        context = TextRule.emptyToNull(context);
        decision = TextRule.emptyToNull(decision);
        alternatives = TextRule.emptyToNull(alternatives);
        consequences = TextRule.emptyToNull(consequences);
        ownerActorId = TextRule.emptyToNull(ownerActorId);
        originRef = TextRule.emptyToNull(originRef);
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(id.number() < 1, "id", ValidationReason.MUST_BE_POSITIVE)
                .when((status == AdrStatus.PROPOSED) == (decidedAt != null), "decided_at", ValidationReason.EXISTS_ONLY_FOR,
                        "a decided status")
                .when((status == AdrStatus.SUPERSEDED) == (supersededBy == null), "superseded_by",
                        ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, AdrStatus.SUPERSEDED.name())
                .when(Objects.equals(supersededBy, id), "superseded_by", ValidationReason.MUST_DIFFER_FROM, "id")
                .list();
    }

    /** The text of a decided record is kept as it was decided: a change of it is refused. */
    public void requireEditable() {
        if (!status.editable()) {
            throw new TransitionException(TransitionCode.ADR_DECIDED, List.of(id.value(), status.name()));
        }
    }

    /** The record with its status changed; a decision (accepted or rejected) records {@code now} as the decision time. */
    public Adr moved(AdrStatus to, @Nullable AdrId by, Instant now) {
        Instant decided = status == AdrStatus.PROPOSED ? now : decidedAt;
        return new Adr(id, projectId, title, to, context, decision, alternatives, consequences, decided, by,
                ownerActorId, originRef, version, createdAt, now, createdBy);
    }

    /** The record with new text (the caller has checked that it is still editable). */
    public Adr edited(String newTitle, @Nullable String newContext, @Nullable String newDecision,
            @Nullable String newAlternatives, @Nullable String newConsequences, @Nullable String newOwner,
            @Nullable String newOriginRef, Instant now) {
        return new Adr(id, projectId, newTitle, status, newContext, newDecision, newAlternatives, newConsequences,
                decidedAt, supersededBy, newOwner, newOriginRef, version, createdAt, now, createdBy);
    }

    /** The id of the record that superseded this one as text, or null when none did. */
    public @Nullable String supersededByText() {
        return supersededBy == null ? null : supersededBy.value();
    }

    /** The record after its row was written: the next version. */
    public Adr withVersion(long newVersion) {
        return new Adr(id, projectId, title, status, context, decision, alternatives, consequences, decidedAt,
                supersededBy, ownerActorId, originRef, newVersion, createdAt, updatedAt, createdBy);
    }
}
