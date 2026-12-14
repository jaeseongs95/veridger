// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.springframework.stereotype.Component;

/**
 * The checks every test case write makes first: the project uses test cases ({@code TESTS_DISABLED} otherwise), and the
 * milestone, named by its id or its name, is one of the project.
 */
@Component
public class TestMilestones {

    /** A milestone of a test case write or read: its id and its name. */
    public record Milestone(String id, String name) {
    }

    private final ProjectAttributeService attributes;
    private final MilestoneRepository milestones;

    public TestMilestones(ProjectAttributeService attributes, MilestoneRepository milestones) {
        this.attributes = attributes;
        this.milestones = milestones;
    }

    /** Refuses a project that does not use test cases. */
    public void requireEnabled(String project) {
        if (!attributes.of(project).testsEnabled()) {
            throw new TransitionException(TransitionCode.TESTS_DISABLED, List.of(project));
        }
    }

    /** The milestone of the project named by {@code id} or, when no id is given, by {@code name}. */
    public Milestone milestone(String project, String id, String name) {
        MilestoneRepository.Stored stored = stored(project, id, name);
        return new Milestone(stored.id(), stored.name());
    }

    private MilestoneRepository.Stored stored(String project, String id, String name) {
        if (id != null && !id.isBlank()) {
            return milestones.findById(project, id.strip())
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", id.strip())));
        }
        if (name == null || name.isBlank()) {
            throw ValidationException.invalid("milestone_id", ValidationReason.REQUIRED);
        }
        return milestones.find(project, name.strip())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", name.strip())));
    }

    /** As {@link #milestone}, refusing a milestone that no longer accepts work. */
    public Milestone activeMilestone(String project, String id, String name) {
        MilestoneRepository.Stored stored = stored(project, id, name);
        if (!stored.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(stored.name(), stored.status().name()));
        }
        return new Milestone(stored.id(), stored.name());
    }
}
