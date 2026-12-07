// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.TextRule;

/**
 * Finds the milestone a caller names: by its id ({@code milestone_id}), by its current name ({@code milestone}), or by both. The
 * id stays the same when the milestone is renamed, so a caller that holds the id reaches the same milestone after another one
 * renamed it. When both are given they must name the same milestone: a name that is not the current name of that id is refused
 * ({@code VALIDATION_FAILED} on {@code milestone_id}, naming the current name), so that a call made with an old name and the id
 * is not applied as if the name still held. A milestone that is not in the project is {@code NOT_FOUND}, for reads and writes
 * alike.
 */
@Component
public class MilestoneRefs {

    private final MilestoneRepository milestones;

    public MilestoneRefs(MilestoneRepository milestones) {
        this.milestones = milestones;
    }

    /** Whether a milestone is named at all (a blank value names none). */
    public static boolean named(String rawId, String rawName) {
        return (rawId != null && !rawId.isBlank()) || (rawName != null && !rawName.isBlank());
    }

    /**
     * The milestone named by {@code rawId}, {@code rawName} or both in {@code project}; empty when neither is given.
     *
     * @throws LookupException NOT_FOUND when no milestone of the project has that id or name
     * @throws ValidationException when the id or the name breaks its rule, or when both are given and the name is not the
     *         current name of the milestone of that id
     */
    public Optional<MilestoneService.Milestone> find(String project, String rawId, String rawName) {
        String id = MilestoneIds.optional(rawId);
        String name = TextRule.MILESTONE_NAME.optional(rawName);
        if (id == null) {
            return name == null ? Optional.empty() : Optional.of(view(milestones.find(project, name)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", name)))));
        }
        MilestoneRepository.Stored found = milestones.findById(project, id)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", id)));
        if (name != null && !Objects.equals(name, found.name())) {
            throw ValidationException.invalid(MilestoneIds.FIELD, ValidationReason.MUST_MATCH, found.name());
        }
        return Optional.of(view(found));
    }

    private static MilestoneService.Milestone view(MilestoneRepository.Stored row) {
        return new MilestoneService.Milestone(row.id(), row.name(), row.description(), row.status(), row.sortOrder());
    }

    /**
     * The milestone named by {@code rawId}, {@code rawName} or both in {@code project}.
     *
     * @throws ValidationException REQUIRED on {@code milestone} when neither is given, or as {@link #find}
     * @throws LookupException as {@link #find}
     */
    public MilestoneService.Milestone require(String project, String rawId, String rawName) {
        return find(project, rawId, rawName)
                .orElseThrow(() -> ValidationException.invalid("milestone", ValidationReason.REQUIRED));
    }
}
