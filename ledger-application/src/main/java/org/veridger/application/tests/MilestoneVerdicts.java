// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;

/**
 * The one verdict on whether a milestone is ready to close, which the screens, the tools and the change of its status share:
 * the counts of its items and tests with, under the coverage gate of its project, its records that are neither checked nor
 * waived. It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor
public class MilestoneVerdicts {

    private final ProjectAttributeService attributes;
    private final RecordChecks recordChecks;
    private final LaterPasses laterPasses;

    /** A record that keeps a milestone from being closed. */
    public record Unchecked(HistoryEntity kind, String id, RecordChecks.Standing standing) {
    }

    /**
     * A milestone, its state and the records that are not checked; {@code coverage} is what was read of its records, null where
     * the verdict did not need them.
     */
    public record Verdict(MilestoneRepository.Readiness row, MilestoneReadinessState state, List<Unchecked> unchecked,
            RecordChecks.@Nullable Coverage coverage) {
    }

    /** The rows whose unmet tests are those that keep a milestone from being closed ({@link LaterPasses}). */
    public List<MilestoneRepository.Readiness> counted(String project, List<MilestoneRepository.Readiness> rows) {
        return laterPasses.counted(project, rows);
    }

    /**
     * The verdicts on the milestones of one project, in their order. The records are read only where they can change the
     * answer: for a milestone that is not archived and that its items and tests leave ready to close.
     */
    public List<Verdict> of(String project, List<MilestoneRepository.Readiness> found) {
        List<MilestoneRepository.Readiness> rows = counted(project, found);
        List<String> ready = rows.stream()
                .filter(row -> row.status() != MilestoneStatus.ARCHIVED
                        && state(row, 0) == MilestoneReadinessState.READY_TO_CLOSE)
                .map(MilestoneRepository.Readiness::id).toList();
        Map<String, RecordChecks.Coverage> read = coverage(project, ready);
        return rows.stream().map(row -> {
            RecordChecks.Coverage coverage = read.get(row.id());
            List<Unchecked> own = coverage == null ? List.of() : unchecked(coverage);
            return new Verdict(row, state(row, own.size()), own, coverage);
        }).toList();
    }

    /** The records of each milestone that are neither checked nor waived, by milestone; none when the gate is off. */
    public Map<String, List<Unchecked>> unchecked(String project, List<String> milestoneIds) {
        return coverage(project, milestoneIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> unchecked(e.getValue())));
    }

    private Map<String, RecordChecks.Coverage> coverage(String project, List<String> milestoneIds) {
        return milestoneIds.isEmpty() || attributes.of(project).coverageGateOff() ? Map.of()
                : recordChecks.milestones(project, milestoneIds);
    }

    private static List<Unchecked> unchecked(RecordChecks.Coverage coverage) {
        return coverage.kinds().stream().flatMap(kind -> kind.rows().stream())
                .filter(row -> !RecordChecks.passes(row.standing()))
                .map(row -> new Unchecked(row.kind(), row.id(), row.standing())).toList();
    }

    /** The state that the counts of a milestone and its number of unchecked records make. */
    public static MilestoneReadinessState state(MilestoneRepository.Readiness row, long uncheckedRecords) {
        return MilestoneReadinessState.classify(row.totalIssues(), row.openIssues(), row.totalSpecs(), row.openSpecs(),
                row.totalTasks(), row.openTasks(), row.testsUnmet(), uncheckedRecords);
    }
}
