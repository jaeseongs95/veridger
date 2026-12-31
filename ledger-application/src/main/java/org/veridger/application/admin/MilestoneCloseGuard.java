// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.RecordChecks;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.ProjectId;

/**
 * Tells whether milestones may leave work: each has to be ready to close or empty and, under the coverage gate of its project,
 * have no record that is neither checked nor waived. Nobody can go past it. It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class MilestoneCloseGuard {

    /** The most items that a refused change of status names; the rest is told as a number. */
    private static final int MAX_BLOCKED_SUMMARY_ITEMS = 5;

    private final MilestoneRepository milestones;
    private final ProjectAttributeService attributes;
    private final RecordChecks recordChecks;

    /**
     * Refuses the change to {@code target} when one of the milestones is not ready for it.
     *
     * @throws TransitionException MILESTONE_NOT_READY, naming the milestones that are not
     */
    void requireAllReady(ProjectId project, MilestoneStatus target, List<MilestoneRepository.Stored> candidates) {
        Map<String, MilestoneRepository.Readiness> readinessById = milestones.readiness(project.value(), true).stream()
                .collect(Collectors.toMap(MilestoneRepository.Readiness::id, Function.identity(),
                        (existing, ignored) -> existing));
        List<String> blocked = new ArrayList<>();
        for (var milestone : candidates) {
            var readiness = readinessById.get(milestone.id());
            MilestoneReadinessState state = readiness == null ? MilestoneReadinessState.EMPTY
                    : readiness.readinessState();
            long unchecked = uncheckedRecords(project, milestone.id());
            long testsUnmet = readiness == null ? 0L : readiness.testsUnmet();
            if (state == MilestoneReadinessState.BLOCKED || testsUnmet > 0L || unchecked > 0L) {
                blocked.add(milestone.name() + " (" + state.name()
                        + (testsUnmet > 0L ? ", tests_unmet=" + testsUnmet : "")
                        + (unchecked > 0L ? ", coverage_incomplete=" + unchecked : "") + ")");
            }
        }
        if (!blocked.isEmpty()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_READY,
                    List.of(target.name(), String.valueOf(blocked.size()), summarizeBlocked(blocked)));
        }
    }

    /** Under the coverage gate of the project, how many records of the milestone are neither checked nor waived; else none. */
    private long uncheckedRecords(ProjectId project, String milestoneId) {
        if (attributes.of(project.value()).coverageGateOff()) {
            return 0L;
        }
        return recordChecks.milestone(project.value(), milestoneId).kinds().stream().flatMap(k -> k.rows().stream())
                .filter(r -> !RecordChecks.passes(r.standing())).count();
    }

    private static String summarizeBlocked(List<String> blocked) {
        if (blocked.size() <= MAX_BLOCKED_SUMMARY_ITEMS) {
            return String.join(", ", blocked);
        }
        String head = String.join(", ", blocked.subList(0, MAX_BLOCKED_SUMMARY_ITEMS));
        return ErrorPhrase.AND_MORE.text(head, blocked.size() - MAX_BLOCKED_SUMMARY_ITEMS);
    }
}
