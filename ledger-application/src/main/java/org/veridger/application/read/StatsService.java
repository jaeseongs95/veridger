// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.StatsQueryRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/** Summary counts of issues, specifications, tasks, and milestone criteria, optionally scoped to one milestone. */
@Service
@Transactional(readOnly = true)
public class StatsService {

    public record StatsQuery(String project, String bucket, String milestone) {

        public StatsQuery(String project, String bucket) {
            this(project, bucket, null);
        }

        public StatsQuery {
            project = Texts.nullIfBlank(project);
            bucket = Texts.nullIfBlank(bucket);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
        }
    }

    public record DayCount(LocalDate day, long issues, long specs, long tasks) {
    }

    public record ReadinessSummary(String name, String description, String status, long openIssues, long totalIssues,
            long openSpecs, long totalSpecs, long openTasks, long totalTasks, long criteriaTotal, long criteriaMet,
            long criteriaNotMet, long criteriaAwaitingVerification) {
    }

    public record Stats(long issues, long specs, long tasks, long criteria,
            Map<String, Long> issuesByStatus, Map<String, Long> issuesBySeverity,
            Map<String, Long> specsByStatus, Map<String, Long> tasksByState,
            Map<String, Long> criteriaByState, List<DayCount> createdPerDay, ReadinessSummary readiness) {

        public Stats(long issues, long specs, long tasks, long criteria,
                Map<String, Long> issuesByStatus, Map<String, Long> issuesBySeverity,
                Map<String, Long> specsByStatus, Map<String, Long> tasksByState,
                Map<String, Long> criteriaByState, List<DayCount> createdPerDay) {
            this(issues, specs, tasks, criteria, issuesByStatus, issuesBySeverity, specsByStatus, tasksByState,
                    criteriaByState, createdPerDay, null);
        }
    }

    private final StatsQueryRepository queries;
    private final CommonCodeRepository codes;
    private final MilestoneRepository milestones;

    public StatsService(StatsQueryRepository queries, CommonCodeRepository codes) {
        this(queries, codes, null);
    }

    @Autowired
    public StatsService(StatsQueryRepository queries, CommonCodeRepository codes, MilestoneRepository milestones) {
        this.queries = queries;
        this.codes = codes;
        this.milestones = milestones;
    }

    public Stats stats(StatsQuery q) {
        ProjectId project = q.project() == null ? null : ProjectId.of(q.project());
        if (q.milestone() != null && project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET, "milestone");
        }
        boolean withDays = false;
        if (q.bucket() != null) {
            if (!"day".equals(q.bucket())) {
                throw ValidationException.invalid("bucket", ValidationReason.UNKNOWN_VALUE, List.of("day"), q.bucket());
            }
            withDays = true;
        }
        String milestoneId = null;
        ReadinessSummary readiness = null;
        if (q.milestone() != null && milestones != null) {
            var found = milestones.find(project.value(), q.milestone());
            if (found.isEmpty()) {
                return emptyStats();
            }
            milestoneId = found.orElseThrow().id();
            for (MilestoneRepository.Readiness r : milestones.readiness(project.value(), true)) {
                if (Objects.equals(r.id(), milestoneId)) {
                    readiness = new ReadinessSummary(r.name(), r.description(), r.status().name(),
                            r.openIssues(), r.totalIssues(), r.openSpecs(), r.totalSpecs(), r.openTasks(),
                            r.totalTasks(), r.criteriaTotal(), r.criteriaMet(), r.criteriaNotMet(),
                            r.criteriaAwaitingVerification());
                    break;
                }
            }
        }
        StatsQueryRepository.IssueBreakdown issues = milestoneId == null ? queries.issueBreakdown(project)
                : queries.issueBreakdown(project, milestoneId);
        Map<String, Long> issuesByStatus = fillEnum(IssueStatus.values(), issues.byStatus());
        Map<String, Long> issuesBySeverity = fillSeverities(issues.bySeverity());
        Map<String, Long> specsByStatus = fillEnum(SpecStatus.values(),
                milestoneId == null ? queries.specsByStatus(project) : queries.specsByStatus(project, milestoneId));
        Map<String, Long> tasksByState = fillEnum(TaskState.values(),
                milestoneId == null ? queries.tasksByState(project) : queries.tasksByState(project, milestoneId));
        Map<String, Long> criteriaByState = fillEnum(CriterionState.values(),
                milestoneId == null ? queries.criteriaByState(project) : queries.criteriaByState(project, milestoneId));

        List<DayCount> perDay = withDays ? buildDayCounts(project, milestoneId) : List.of();
        return new Stats(
                sum(issuesByStatus),
                sum(specsByStatus),
                sum(tasksByState),
                sum(criteriaByState),
                issuesByStatus,
                issuesBySeverity,
                specsByStatus,
                tasksByState,
                criteriaByState,
                perDay,
                readiness);
    }

    /** Lightweight single-table issue count for a project (or the whole ledger when blank/null). */
    public long countIssues(String project) {
        String scope = Texts.nullIfBlank(project);
        return queries.countIssues(scope == null ? null : ProjectId.of(scope));
    }

    /** Lightweight single-table spec count for a project (or the whole ledger when blank/null). */
    public long countSpecs(String project) {
        String scope = Texts.nullIfBlank(project);
        return queries.countSpecs(scope == null ? null : ProjectId.of(scope));
    }

    /** Lightweight single-table task count for a project (or the whole ledger when blank/null). */
    public long countTasks(String project) {
        String scope = Texts.nullIfBlank(project);
        return queries.countTasks(scope == null ? null : ProjectId.of(scope));
    }

    /** Lightweight single-table milestone criterion count for a project (or the whole ledger when blank/null). */
    public long countCriteria(String project) {
        String scope = Texts.nullIfBlank(project);
        return queries.countCriteria(scope == null ? null : ProjectId.of(scope));
    }

    private Stats emptyStats() {
        return new Stats(0L, 0L, 0L, 0L,
                fillEnum(IssueStatus.values(), Map.of()),
                fillSeverities(Map.of()),
                fillEnum(SpecStatus.values(), Map.of()),
                fillEnum(TaskState.values(), Map.of()),
                fillEnum(CriterionState.values(), Map.of()),
                List.of(), null);
    }

    private List<DayCount> buildDayCounts(ProjectId project, String milestoneId) {
        Map<LocalDate, Long> issues = milestoneId == null ? queries.issuesCreatedPerDay(project)
                : queries.issuesCreatedPerDay(project, milestoneId);
        Map<LocalDate, Long> specs = milestoneId == null ? queries.specsCreatedPerDay(project)
                : queries.specsCreatedPerDay(project, milestoneId);
        Map<LocalDate, Long> tasks = milestoneId == null ? queries.tasksCreatedPerDay(project)
                : queries.tasksCreatedPerDay(project, milestoneId);
        Set<LocalDate> allDays = new TreeSet<>();
        allDays.addAll(issues.keySet());
        allDays.addAll(specs.keySet());
        allDays.addAll(tasks.keySet());
        List<DayCount> out = new ArrayList<>(allDays.size());
        for (LocalDate day : allDays) {
            out.add(new DayCount(
                    day,
                    issues.getOrDefault(day, 0L),
                    specs.getOrDefault(day, 0L),
                    tasks.getOrDefault(day, 0L)));
        }
        return out;
    }

    private Map<String, Long> fillSeverities(Map<String, Long> actual) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (CommonCode code : codes.catalog(CodeGroup.ISSUE_SEVERITY).entries()) {
            out.put(code.code().value(), actual.getOrDefault(code.code().value(), 0L));
        }
        for (Map.Entry<String, Long> e : actual.entrySet()) {
            out.putIfAbsent(e.getKey(), e.getValue());
        }
        return out;
    }

    private static <E extends Enum<E>> Map<String, Long> fillEnum(E[] values, Map<String, Long> actual) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (E v : values) {
            out.put(v.name(), actual.getOrDefault(v.name(), 0L));
        }
        return out;
    }

    private static long sum(Map<String, Long> map) {
        long total = 0L;
        for (long count : map.values()) {
            total += count;
        }
        return total;
    }
}
