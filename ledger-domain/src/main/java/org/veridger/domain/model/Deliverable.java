// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableOrigin;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.InsertOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * A universal work deliverable attached to an {@code ISSUE}, {@code SPEC}, or {@code TASK}, with optional
 * external inspection/check metadata and attachment bundle link. {@code locationKey} is the non-null, non-empty
 * ANSI uniqueness key derived from {@code location} ({@code "<none>"} when {@code location} is null, {@code location}
 * otherwise) so distinct locations with the same {@code deliverableRef} remain distinct while null locations
 * deduplicate consistently across DBMSes including Oracle.
 */
@Table("deliverable")
public record Deliverable(@Id Long id, DeliverableTarget targetEntity, String targetId, CodeValue kind,
        String deliverableRef, @Nullable String location, @InsertOnlyProperty String locationKey, String summary,
        @Nullable String checkRef, @Nullable CheckResult checkResult, @Nullable Instant checkedAt,
        @Nullable String attachmentId, ActorId recordedBy, Instant recordedAt, DeliverableOrigin origin) implements SelfConsistent {

    /** Non-empty ANSI sentinel stored in {@code location_key} when {@code location} is {@code null}. */
    public static final String NO_LOCATION_KEY = "<none>";

    public Deliverable {
        location = TextRule.emptyToNull(location);
        locationKey = locationKeyOf(location);
        checkRef = TextRule.emptyToNull(checkRef);
        attachmentId = TextRule.emptyToNull(attachmentId);
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(checkResult != null && checkRef == null, "check_ref", ValidationReason.REQUIRED_WHEN_SET, "check_result")
                .list();
    }

    /** Derives the non-null, non-empty ANSI uniqueness key for a nullable {@code location}. */
    public static String locationKeyOf(@Nullable String location) {
        String normalized = TextRule.emptyToNull(location);
        return normalized == null ? NO_LOCATION_KEY : normalized;
    }

    /** Records a new native deliverable on an issue, spec, or task. */
    public static Deliverable record(long id, DeliverableTarget targetEntity, String targetId, CodeValue kind,
            String deliverableRef, @Nullable String location, String summary, @Nullable String checkRef,
            @Nullable CheckResult checkResult, @Nullable Instant checkedAt, @Nullable String attachmentId, ActorId by,
            Instant now) {
        String normalizedLocation = TextRule.LOCATION.optional(location);
        return new Deliverable(id, targetEntity, targetId, kind, TextRule.DELIVERABLE_REF.required(deliverableRef),
                normalizedLocation, locationKeyOf(normalizedLocation), TextRule.DELIVERABLE_SUMMARY.required(summary),
                TextRule.CHECK_REF.optional(checkRef), checkResult, checkedAt,
                VisibleText.hasVisibleGlyph(attachmentId) ? VisibleText.text("attachment_id", attachmentId, false, true) : null,
                by, now, DeliverableOrigin.NATIVE);
    }

    /** Returns an updated deliverable carrying new verification/check metadata. */
    public Deliverable withCheck(@Nullable String newCheckRef, @Nullable CheckResult result,
            @Nullable Instant checkedAt) {
        return new Deliverable(id, targetEntity, targetId, kind, deliverableRef, location, locationKey, summary,
                TextRule.CHECK_REF.optional(newCheckRef), result, checkedAt, attachmentId, recordedBy, recordedAt,
                origin);
    }
}
