// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.VisibleText;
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
    public Milestone milestone(String project, @Nullable String id, @Nullable String name) {
        MilestoneRepository.Stored stored = stored(project, id, name);
        return new Milestone(stored.id(), stored.name());
    }

    private MilestoneRepository.Stored stored(String project, @Nullable String id, @Nullable String name) {
        String givenId = VisibleText.text("milestone_id", id, false, true);
        if (givenId != null) {
            return milestones.findById(project, givenId)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", givenId)));
        }
        String givenName = VisibleText.text("milestone", name, false, true);
        if (givenName == null) {
            throw ValidationException.invalid("milestone_id", ValidationReason.REQUIRED);
        }
        return milestones.find(project, givenName)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", givenName)));
    }

    /** As {@link #milestone}, refusing a milestone that no longer accepts work. */
    public Milestone activeMilestone(String project, @Nullable String id, @Nullable String name) {
        MilestoneRepository.Stored stored = stored(project, id, name);
        if (!stored.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(stored.name(), stored.status().name()));
        }
        return new Milestone(stored.id(), stored.name());
    }

    /**
     * Resolves 0..N active milestones of {@code project} given optional single ({@code milestoneId}, {@code milestone})
     * and/or list ({@code milestoneIds}, {@code milestones}) arguments, deduplicated and ordered by milestone id so
     * callers always lock {@code test_ms_summary} in canonical ascending order.
     */
    public List<Milestone> activeMilestones(String project, @Nullable String milestoneId, @Nullable String milestone,
            @Nullable List<? extends @Nullable String> milestoneIds,
            @Nullable List<? extends @Nullable String> milestoneNames) {
        Map<String, Milestone> byId = new LinkedHashMap<>();
        if (!VisibleText.isBlank("milestone_id", milestoneId)) {
            Milestone m = activeMilestone(project, milestoneId, null);
            byId.put(m.id(), m);
        }
        if (!VisibleText.isBlank("milestone", milestone)) {
            Milestone m = activeMilestone(project, null, milestone);
            byId.put(m.id(), m);
        }
        if (milestoneIds != null) {
            for (String raw : milestoneIds) {
                if (VisibleText.isBlank("milestone_ids", raw)) {
                    throw ValidationException.invalid("milestone_ids", ValidationReason.REQUIRED);
                }
                Milestone m = activeMilestone(project, raw, null);
                byId.put(m.id(), m);
            }
        }
        if (milestoneNames != null) {
            for (String raw : milestoneNames) {
                if (VisibleText.isBlank("milestones", raw)) {
                    throw ValidationException.invalid("milestones", ValidationReason.REQUIRED);
                }
                Milestone m = activeMilestone(project, null, raw);
                byId.put(m.id(), m);
            }
        }
        List<Milestone> sorted = new ArrayList<>(byId.values());
        sorted.sort(Comparator.comparing(Milestone::id));
        return List.copyOf(sorted);
    }

    /**
     * Refuses ({@link TransitionCode#MILESTONE_NOT_ACTIVE}) when one of {@code ids} names a milestone of {@code project} that
     * no longer takes work (closed or archived): what it holds is its record, and a change through another path (a sync, a
     * save of a case, a decision on a waiver) may not rewrite it, as an unlink or a new link may not. Missing ids are left to the caller.
     */
    public void requireAccepting(String project, Collection<String> ids) {
        for (String id : new TreeSet<>(ids)) {
            Optional<MilestoneRepository.Stored> found = milestones.findById(project, id);
            if (found.isPresent() && !found.orElseThrow().status().acceptsWork()) {
                MilestoneRepository.Stored ms = found.orElseThrow();
                throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE, List.of(ms.name(), ms.status().name()));
            }
        }
    }

    /**
     * The milestones whose record a save that changes the state or the tags of one case touches, given its {@code links}: a
     * milestone that counts the case and, when the save brings a retired case back, one that holds it disabled too. The result
     * goes to {@link #requireAccepting}. A sync needs no such rule: it refuses a retired case and changes no tags.
     */
    static Set<String> recordsTouched(Collection<TestCaseRepository.CaseMilestone> links, boolean reactivated) {
        return links.stream().filter(link -> reactivated || !link.disabled())
                .map(TestCaseRepository.CaseMilestone::milestoneId).collect(Collectors.toUnmodifiableSet());
    }
}
