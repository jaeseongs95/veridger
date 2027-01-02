// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.MilestoneVerdicts;
import org.veridger.application.tests.RecordChecks;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.ProjectId;

/**
 * Tells whether milestones may leave work: each has to be ready to close or empty by {@link MilestoneVerdicts}. Nobody can go
 * past it. It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class MilestoneCloseGuard {

    /** The most reasons that a refused change of status names; the rest is told as a number. */
    private static final int MAX_BLOCKED_SUMMARY_ITEMS = 5;

    private final MilestoneRepository milestones;
    private final MilestoneVerdicts verdicts;

    /**
     * Refuses the change to {@code target} when one of the milestones is not ready for it. The refusal names what is left in
     * words, and its details hold the project, the milestones, each unchecked record and
     * the names of the milestones that hold one.
     *
     * @throws TransitionException MILESTONE_NOT_READY
     */
    void requireAllReady(ProjectId project, MilestoneStatus target, List<MilestoneRepository.Stored> candidates) {
        Set<String> asked = candidates.stream().map(MilestoneRepository.Stored::id).collect(Collectors.toSet());
        Map<String, MilestoneRepository.Readiness> readinessById = verdicts.counted(project.value(),
                        milestones.readiness(project.value(), true).stream().filter(row -> asked.contains(row.id())).toList())
                .stream().collect(Collectors.toMap(MilestoneRepository.Readiness::id, Function.identity(),
                        (existing, ignored) -> existing));
        Map<String, List<MilestoneVerdicts.Unchecked>> unchecked = verdicts.unchecked(project.value(),
                candidates.stream().map(MilestoneRepository.Stored::id).toList());
        List<String> reasons = new ArrayList<>();
        Map<String, String> blocked = new LinkedHashMap<>();
        List<String> records = new ArrayList<>();
        List<String> withRecords = new ArrayList<>();
        for (var milestone : candidates) {
            var readiness = readinessById.get(milestone.id());
            List<MilestoneVerdicts.Unchecked> own = unchecked.getOrDefault(milestone.id(), List.of());
            if (readiness == null || MilestoneVerdicts.state(readiness, own.size()) != MilestoneReadinessState.BLOCKED) {
                continue;
            }
            blocked.put(milestone.id(), milestone.name());
            long open = readiness.openIssues() + readiness.openSpecs() + readiness.openTasks();
            if (open > 0) {
                reasons.add(ErrorPhrase.MILESTONE_OPEN_ITEMS.text(milestone.name(), open));
            }
            if (readiness.testsUnmet() > 0) {
                reasons.add(ErrorPhrase.MILESTONE_UNMET_TESTS.text(milestone.name(), readiness.testsUnmet()));
            }
            own.forEach(record -> {
                reasons.add(reason(milestone.name() + ": " + record.id(), record.standing()));
                records.add(record.kind().token() + ":" + record.id() + ":" + record.standing().name());
            });
            if (!own.isEmpty()) {
                withRecords.add(milestone.name());
            }
        }
        if (!blocked.isEmpty()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_READY,
                    List.of(target.name(), String.valueOf(blocked.size()), summarize(reasons)),
                    Map.of("project", List.of(project.value()), "milestone", List.copyOf(blocked.keySet()),
                            "records", records, "unchecked_milestone", withRecords));
        }
    }

    private static String reason(String record, RecordChecks.Standing standing) {
        return switch (standing) {
            case NO_CASE -> ErrorPhrase.RECORD_NO_CASE.text(record);
            case FAILED -> ErrorPhrase.RECORD_FAILED.text(record);
            case NOT_RUN -> ErrorPhrase.RECORD_NOT_RUN.text(record);
            case PARTIAL -> ErrorPhrase.RECORD_PARTIAL.text(record);
            case WAIVED, CONFIRMED, CONFIRMED_UNSPLIT -> throw new IllegalArgumentException("passes: " + standing);
        };
    }

    private static String summarize(List<String> reasons) {
        String head = reasons.stream().limit(MAX_BLOCKED_SUMMARY_ITEMS)
                .reduce(ErrorPhrase.BOTH::text).orElse("");
        return reasons.size() <= MAX_BLOCKED_SUMMARY_ITEMS ? head
                : ErrorPhrase.AND_MORE.text(head, reasons.size() - MAX_BLOCKED_SUMMARY_ITEMS);
    }
}
