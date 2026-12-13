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
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.StatsQueryRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/** Summary counts of issues, specifications, tasks, and milestone criteria, optionally scoped to one milestone. */
@Service
@Transactional(readOnly = true)
public class StatsService {

    public record StatsQuery(String project, String bucket, String milestone, String milestoneId) {

        public StatsQuery(String project, String bucket, String milestone) {
            this(project, bucket, milestone, null);
        }

        public StatsQuery(String project, String bucket) {
            this(project, bucket, null);
        }

        public StatsQuery {
            project = Texts.nullIfBlank(project);
            bucket = Texts.nullIfBlank(bucket);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record DayCount(LocalDate day, long issues, long specs, long tasks) {
    }

    public record ReadinessSummary(String milestoneId, String name, String description, String status, long openIssues,
            long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks, long criteriaTotal,
            long criteriaMet, long criteriaNotMet, long criteriaAwaitingVerification) {
    }

    /** The key of {@link Stats#projectsByKind()} that counts the projects without a main kind. */
    public static final String UNSPECIFIED_KIND = "unspecified";

    /**
     * The counts; {@code projectsByKind} is given only for the whole ledger (no project named): the projects by their main kind,
     * each project once, and under {@link #UNSPECIFIED_KIND} the projects without a main kind.
     */
    public record Stats(long issues, long specs, long tasks, long criteria,
            Map<String, Long> issuesByStatus, Map<String, Long> issuesBySeverity,
            Map<String, Long> specsByStatus, Map<String, Long> tasksByState,
            Map<String, Long> criteriaByState, List<DayCount> createdPerDay, ReadinessSummary readiness,
            Map<String, Long> projectsByKind) {

        public Stats(long issues, long specs, long tasks, long criteria,
                Map<String, Long> issuesByStatus, Map<String, Long> issuesBySeverity,
                Map<String, Long> specsByStatus, Map<String, Long> tasksByState,
                Map<String, Long> criteriaByState, List<DayCount> createdPerDay, ReadinessSummary readiness) {
            this(issues, specs, tasks, criteria, issuesByStatus, issuesBySeverity, specsByStatus, tasksByState,
                    criteriaByState, createdPerDay, readiness, null);
        }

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
    private final ProjectAttrRepository attributes;

    public StatsService(StatsQueryRepository queries, CommonCodeRepository codes) {
        this(queries, codes, null, null);
    }

    public StatsService(StatsQueryRepository queries, CommonCodeRepository codes, MilestoneRepository milestones) {
        this(queries, codes, milestones, null);
    }

    @Autowired
    public StatsService(StatsQueryRepository queries, CommonCodeRepository codes, MilestoneRepository milestones,
            ProjectAttrRepository attributes) {
        this.queries = queries;
        this.codes = codes;
        this.milestones = milestones;
        this.attributes = attributes;
    }

    public Stats stats(StatsQuery q) {
        return stats(q, null);
    }

    public Stats stats(StatsQuery q, Set<ProjectId> allowedProjects) {
        ProjectId project = q.project() == null ? null : ProjectId.of(q.project());
        boolean narrowed = MilestoneFilters.named(q.milestoneId(), q.milestone());
        if (narrowed && project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET,
                    q.milestoneId() != null ? MilestoneIds.FIELD : "milestone");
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
        if (narrowed && milestones != null) {
            milestoneId = MilestoneFilters.resolve(milestones, project, q.milestoneId(), q.milestone());
            for (MilestoneRepository.Readiness r : milestones.readiness(project.value(), true)) {
                if (Objects.equals(r.id(), milestoneId)) {
                    readiness = new ReadinessSummary(r.id(), r.name(), r.description(), r.status().name(),
                            r.openIssues(), r.totalIssues(), r.openSpecs(), r.totalSpecs(), r.openTasks(),
                            r.totalTasks(), r.criteriaTotal(), r.criteriaMet(), r.criteriaNotMet(),
                            r.criteriaAwaitingVerification());
                    break;
                }
            }
        }
        StatsQueryRepository.IssueBreakdown issues = allowedProjects == null
                ? (milestoneId == null ? queries.issueBreakdown(project) : queries.issueBreakdown(project, milestoneId))
                : queries.issueBreakdown(project, milestoneId, allowedProjects);
        Map<String, Long> issuesByStatus = fillEnum(IssueStatus.values(), issues.byStatus());
        Map<String, Long> issuesBySeverity = fillSeverities(issues.bySeverity());
        Map<String, Long> specsByStatus = fillEnum(SpecStatus.values(),
                allowedProjects == null
                        ? (milestoneId == null ? queries.specsByStatus(project) : queries.specsByStatus(project, milestoneId))
                        : queries.specsByStatus(project, milestoneId, allowedProjects));
        Map<String, Long> tasksByState = fillEnum(TaskState.values(),
                allowedProjects == null
                        ? (milestoneId == null ? queries.tasksByState(project) : queries.tasksByState(project, milestoneId))
                        : queries.tasksByState(project, milestoneId, allowedProjects));
        Map<String, Long> criteriaByState = fillEnum(CriterionState.values(),
                allowedProjects == null
                        ? (milestoneId == null ? queries.criteriaByState(project) : queries.criteriaByState(project, milestoneId))
                        : queries.criteriaByState(project, milestoneId, allowedProjects));

        List<DayCount> perDay = withDays ? buildDayCounts(project, milestoneId, allowedProjects) : List.of();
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
                readiness,
                project == null ? projectsByKind(allowedProjects) : null);
    }

    /** The projects by their main kind, the active kinds in their order first (0 when none), then {@link #UNSPECIFIED_KIND}. */
    private Map<String, Long> projectsByKind(Set<ProjectId> allowedProjects) {
        if (attributes == null) {
            return null;
        }
        Map<String, Long> counted = allowedProjects == null
                ? attributes.countByMainCode(ProjectAttrDef.KIND)
                : attributes.countByMainCode(ProjectAttrDef.KIND, allowedProjects);
        Map<String, Long> byKind = new LinkedHashMap<>();
        for (CommonCode code : codes.catalog(CodeGroup.PROJECT_KIND).entries()) {
            byKind.put(code.code().value(), 0L);
        }
        counted.forEach((code, n) -> {
            if (code != null) {
                byKind.put(code, n);
            }
        });
        byKind.put(UNSPECIFIED_KIND, counted.getOrDefault(null, 0L));
        return byKind;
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


    private List<DayCount> buildDayCounts(ProjectId project, String milestoneId, Set<ProjectId> allowedProjects) {
        Map<LocalDate, Long> issues = allowedProjects == null
                ? (milestoneId == null ? queries.issuesCreatedPerDay(project) : queries.issuesCreatedPerDay(project, milestoneId))
                : queries.issuesCreatedPerDay(project, milestoneId, allowedProjects);
        Map<LocalDate, Long> specs = allowedProjects == null
                ? (milestoneId == null ? queries.specsCreatedPerDay(project) : queries.specsCreatedPerDay(project, milestoneId))
                : queries.specsCreatedPerDay(project, milestoneId, allowedProjects);
        Map<LocalDate, Long> tasks = allowedProjects == null
                ? (milestoneId == null ? queries.tasksCreatedPerDay(project) : queries.tasksCreatedPerDay(project, milestoneId))
                : queries.tasksCreatedPerDay(project, milestoneId, allowedProjects);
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
