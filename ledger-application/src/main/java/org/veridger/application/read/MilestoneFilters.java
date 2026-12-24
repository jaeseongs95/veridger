// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;

/**
 * The milestone a read narrows to, named by its id ({@code milestone_id}), by its current name ({@code milestone}) or by both.
 * A milestone that is not in the project is {@code NOT_FOUND}, so that a mistyped or stale name shows as an error rather than as
 * an empty page; when both are given the name must be the current name of the milestone of that id.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class MilestoneFilters {

    /** Whether a milestone is named (the values are already trimmed to {@code null} when blank). */
    static boolean named(@Nullable String milestoneId, @Nullable String name) {
        return milestoneId != null || name != null;
    }

    /**
     * Whether the read narrows to a milestone.
     *
     * @throws ValidationException REQUIRED_WHEN_SET on {@code project} when a milestone is named without its project
     */
    static boolean narrows(@Nullable ProjectId project, @Nullable String milestoneId, @Nullable String name) {
        boolean narrowed = named(milestoneId, name);
        if (narrowed && project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET,
                    milestoneId != null ? MilestoneIds.FIELD : "milestone");
        }
        return narrowed;
    }

    /** The criteria of a cursor that narrows to the milestone, beside the other filters. */
    static String cursorKey(@Nullable String milestoneId, @Nullable String name) {
        return Objects.toString(milestoneId, "") + "|" + Objects.toString(name, "");
    }

    /**
     * The id of the milestone named in {@code project} (which the caller has required when a milestone is named), or
     * {@code null} when none is named.
     *
     * @throws ValidationException MUST_MATCH on {@code milestone_id} (with the current name) when the name is not the current
     *     name of the milestone of that id
     * @throws LookupException NOT_FOUND when the project has no milestone of that id or name
     */
    static @Nullable String resolve(MilestoneRepository milestones, @Nullable ProjectId project,
            @Nullable String milestoneId, @Nullable String name) {
        if (!named(milestoneId, name)) {
            return null;
        }
        ProjectId scoped = Objects.requireNonNull(project, "project");
        if (milestoneId == null) {
            String requiredName = Objects.requireNonNull(name, "name");
            return milestones.find(scoped.value(), requiredName).map(MilestoneRepository.Stored::id)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", requiredName)));
        }
        MilestoneRepository.Stored found = milestones.findById(scoped.value(), milestoneId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", milestoneId)));
        if (name != null && !Objects.equals(name, found.name())) {
            throw ValidationException.invalid(MilestoneIds.FIELD, ValidationReason.MUST_MATCH, found.name());
        }
        return found.id();
    }
}
