// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;

/**
 * Counts for the statistics tool, of one project (optionally filtered to one milestone) or of the whole ledger.
 */
@Repository
public class StatsQueryRepository {

    private static final String ISSUE_BREAKDOWN_MILESTONE =
            "SELECT severity, status, COUNT(*) AS n FROM issue WHERE project_id = :project "
                    + "AND id IN (SELECT item_id FROM milestone_item WHERE project_id = :project "
                    + "AND item_kind = " + StateParameters.token(HistoryEntity.ISSUE) + " AND milestone_id = :milestoneId) "
                    + "GROUP BY severity, status ORDER BY severity, status";
    private static final String ISSUE_BREAKDOWN_PROJECT =
            "SELECT severity, status, COUNT(*) AS n FROM issue WHERE project_id = :project "
                    + "GROUP BY severity, status ORDER BY severity, status";
    private static final String ISSUE_BREAKDOWN_ALLOWED =
            "SELECT severity, status, COUNT(*) AS n FROM issue WHERE project_id IN (:allowedProjects) "
                    + "GROUP BY severity, status ORDER BY severity, status";
    private static final String ISSUE_BREAKDOWN_ALL =
            "SELECT severity, status, COUNT(*) AS n FROM issue "
                    + "GROUP BY severity, status ORDER BY severity, status";

    private final JdbcClient jdbc;

    public StatsQueryRepository(JdbcClient jdbc) {
        this.jdbc = StateParameters.binding(jdbc);
    }

    /** Issue counts by status and by severity, both from one read of the issues. */
    public record IssueBreakdown(Map<String, Long> byStatus, Map<String, Long> bySeverity) {
    }

    public IssueBreakdown issueBreakdown(@Nullable ProjectId project) {
        return issueBreakdown(project, null, null);
    }

    /**
     * Issues by status and by severity with one {@code GROUP BY status, severity}, optionally filtered to one milestone.
     */
    public IssueBreakdown issueBreakdown(@Nullable ProjectId project, @Nullable String milestoneId) {
        return issueBreakdown(project, milestoneId, null);
    }

    /** Same as {@link #issueBreakdown(ProjectId, String)}, optionally narrowed to {@code allowedProjects}. */
    public IssueBreakdown issueBreakdown(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new IssueBreakdown(new LinkedHashMap<>(), new LinkedHashMap<>());
        }
        if (ProjectScope.spansAllowed(project, allowedProjects)) {
            Map<String, Long> byStatus = new TreeMap<>();
            Map<String, Long> bySeverity = new TreeMap<>();
            // across the allowed projects there is no project, and a milestone filter needs one (refused above)
            for (List<String> chunk : ProjectScope.chunks(Objects.requireNonNull(allowedProjects), ProjectId::value, 1)) {
                bindScope(jdbc.sql(ISSUE_BREAKDOWN_ALLOWED), null, null, chunk).query(rs -> {
                    long n = rs.getLong("n");
                    bySeverity.merge(rs.getString("severity"), n, Long::sum);
                    byStatus.merge(rs.getString("status"), n, Long::sum);
                });
            }
            return new IssueBreakdown(new LinkedHashMap<>(byStatus), new LinkedHashMap<>(bySeverity));
        }
        String sql = project == null ? ISSUE_BREAKDOWN_ALL
                : milestoneId == null ? ISSUE_BREAKDOWN_PROJECT : ISSUE_BREAKDOWN_MILESTONE;
        JdbcClient.StatementSpec spec = bindScope(jdbc.sql(sql), project, milestoneId, null);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        spec.query(rs -> {
            long n = rs.getLong("n");
            bySeverity.merge(rs.getString("severity"), n, Long::sum);
            byStatus.merge(rs.getString("status"), n, Long::sum);
        });
        return new IssueBreakdown(byStatus, bySeverity);
    }

    public Map<String, Long> specsByStatus(@Nullable ProjectId project) {
        return specsByStatus(project, null, null);
    }

    public Map<String, Long> specsByStatus(@Nullable ProjectId project, @Nullable String milestoneId) {
        return specsByStatus(project, milestoneId, null);
    }

    public Map<String, Long> specsByStatus(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new LinkedHashMap<>();
        }
        StringBuilder sql = new StringBuilder("SELECT status AS bucket, COUNT(*) AS n FROM spec");
        appendItemScope(sql, project, milestoneId, HistoryEntity.SPEC, allowedProjects);
        sql.append(" GROUP BY status ORDER BY status");
        return counts(sql.toString(), project, milestoneId, allowedProjects);
    }

    public Map<String, Long> tasksByState(@Nullable ProjectId project) {
        return tasksByState(project, null, null);
    }

    public Map<String, Long> tasksByState(@Nullable ProjectId project, @Nullable String milestoneId) {
        return tasksByState(project, milestoneId, null);
    }

    public Map<String, Long> tasksByState(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new LinkedHashMap<>();
        }
        StringBuilder sql = new StringBuilder("SELECT state AS bucket, COUNT(*) AS n FROM task");
        appendItemScope(sql, project, milestoneId, HistoryEntity.TASK, allowedProjects);
        sql.append(" GROUP BY state ORDER BY state");
        return counts(sql.toString(), project, milestoneId, allowedProjects);
    }

    public Map<String, Long> criteriaByState(@Nullable ProjectId project) {
        return criteriaByState(project, null, null);
    }

    public Map<String, Long> criteriaByState(@Nullable ProjectId project, @Nullable String milestoneId) {
        return criteriaByState(project, milestoneId, null);
    }

    public Map<String, Long> criteriaByState(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new LinkedHashMap<>();
        }
        StringBuilder sql = new StringBuilder("SELECT c.state AS bucket, COUNT(*) AS n FROM milestone_criterion c");
        appendCriterionScope(sql, project, milestoneId, allowedProjects);
        sql.append(" GROUP BY c.state ORDER BY c.state");
        return counts(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** New issues per UTC day, oldest day first. */
    public Map<LocalDate, Long> issuesCreatedPerDay(@Nullable ProjectId project) {
        return issuesCreatedPerDay(project, null, null);
    }

    public Map<LocalDate, Long> issuesCreatedPerDay(@Nullable ProjectId project, @Nullable String milestoneId) {
        return issuesCreatedPerDay(project, milestoneId, null);
    }

    public Map<LocalDate, Long> issuesCreatedPerDay(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new LinkedHashMap<>();
        }
        StringBuilder sql = new StringBuilder("SELECT CAST(created_at AS DATE) AS bucket, COUNT(*) AS n FROM issue");
        appendItemScope(sql, project, milestoneId, HistoryEntity.ISSUE, allowedProjects);
        sql.append(" GROUP BY CAST(created_at AS DATE) ORDER BY CAST(created_at AS DATE)");
        return perDay(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** New specs per UTC day, oldest day first. */
    public Map<LocalDate, Long> specsCreatedPerDay(@Nullable ProjectId project) {
        return specsCreatedPerDay(project, null, null);
    }

    public Map<LocalDate, Long> specsCreatedPerDay(@Nullable ProjectId project, @Nullable String milestoneId) {
        return specsCreatedPerDay(project, milestoneId, null);
    }

    public Map<LocalDate, Long> specsCreatedPerDay(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new LinkedHashMap<>();
        }
        StringBuilder sql = new StringBuilder("SELECT CAST(created_at AS DATE) AS bucket, COUNT(*) AS n FROM spec");
        appendItemScope(sql, project, milestoneId, HistoryEntity.SPEC, allowedProjects);
        sql.append(" GROUP BY CAST(created_at AS DATE) ORDER BY CAST(created_at AS DATE)");
        return perDay(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** New tasks per UTC day, oldest day first. */
    public Map<LocalDate, Long> tasksCreatedPerDay(@Nullable ProjectId project) {
        return tasksCreatedPerDay(project, null, null);
    }

    public Map<LocalDate, Long> tasksCreatedPerDay(@Nullable ProjectId project, @Nullable String milestoneId) {
        return tasksCreatedPerDay(project, milestoneId, null);
    }

    public Map<LocalDate, Long> tasksCreatedPerDay(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return new LinkedHashMap<>();
        }
        StringBuilder sql = new StringBuilder("SELECT CAST(created_at AS DATE) AS bucket, COUNT(*) AS n FROM task");
        appendItemScope(sql, project, milestoneId, HistoryEntity.TASK, allowedProjects);
        sql.append(" GROUP BY CAST(created_at AS DATE) ORDER BY CAST(created_at AS DATE)");
        return perDay(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** Single-table issue count for a project (or the whole ledger when {@code project} is null). */
    public long countIssues(@Nullable ProjectId project) {
        return countIssues(project, null, null);
    }

    public long countIssues(@Nullable ProjectId project, @Nullable String milestoneId) {
        return countIssues(project, milestoneId, null);
    }

    public long countIssues(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return 0L;
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM issue");
        appendItemScope(sql, project, milestoneId, HistoryEntity.ISSUE, allowedProjects);
        return singleCount(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** Single-table spec count for a project (or the whole ledger when {@code project} is null). */
    public long countSpecs(@Nullable ProjectId project) {
        return countSpecs(project, null, null);
    }

    public long countSpecs(@Nullable ProjectId project, @Nullable String milestoneId) {
        return countSpecs(project, milestoneId, null);
    }

    public long countSpecs(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return 0L;
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM spec");
        appendItemScope(sql, project, milestoneId, HistoryEntity.SPEC, allowedProjects);
        return singleCount(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** Single-table task count for a project (or the whole ledger when {@code project} is null). */
    public long countTasks(@Nullable ProjectId project) {
        return countTasks(project, null, null);
    }

    public long countTasks(@Nullable ProjectId project, @Nullable String milestoneId) {
        return countTasks(project, milestoneId, null);
    }

    public long countTasks(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return 0L;
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM task");
        appendItemScope(sql, project, milestoneId, HistoryEntity.TASK, allowedProjects);
        return singleCount(sql.toString(), project, milestoneId, allowedProjects);
    }

    /** Single-table milestone criterion count for a project (or the whole ledger when {@code project} is null). */
    public long countCriteria(@Nullable ProjectId project) {
        return countCriteria(project, null, null);
    }

    public long countCriteria(@Nullable ProjectId project, @Nullable String milestoneId) {
        return countCriteria(project, milestoneId, null);
    }

    public long countCriteria(@Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        requireProjectForMilestone(project, milestoneId);
        if (ProjectScope.excludesAll(project, allowedProjects)) {
            return 0L;
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM milestone_criterion c");
        appendCriterionScope(sql, project, milestoneId, allowedProjects);
        return singleCount(sql.toString(), project, milestoneId, allowedProjects);
    }

    private long singleCount(String sql, @Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        if (ProjectScope.spansAllowed(project, allowedProjects)) {
            return InLists.sum(ProjectScope.chunks(Objects.requireNonNull(allowedProjects), ProjectId::value, 1),
                    chunk -> bindScope(jdbc.sql(sql), null, milestoneId, chunk).query(Long.class).single());
        }
        return bindScope(jdbc.sql(sql), project, milestoneId, null).query(Long.class).single();
    }

    private Map<String, Long> counts(String sql, @Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        if (ProjectScope.spansAllowed(project, allowedProjects)) {
            Map<String, Long> counts = new TreeMap<>();
            for (List<String> chunk : ProjectScope.chunks(Objects.requireNonNull(allowedProjects), ProjectId::value, 1)) {
                bindScope(jdbc.sql(sql), null, milestoneId, chunk)
                        .query((rs, _) -> Map.entry(rs.getString("bucket"), rs.getLong("n"))).list()
                        .forEach(e -> counts.merge(e.getKey(), e.getValue(), Long::sum));
            }
            return new LinkedHashMap<>(counts);
        }
        Map<String, Long> counts = new LinkedHashMap<>();
        bindScope(jdbc.sql(sql), project, milestoneId, null)
                .query((rs, _) -> Map.entry(rs.getString("bucket"), rs.getLong("n"))).list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        return counts;
    }

    private Map<LocalDate, Long> perDay(String sql, @Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
        if (ProjectScope.spansAllowed(project, allowedProjects)) {
            Map<LocalDate, Long> counts = new TreeMap<>();
            for (List<String> chunk : ProjectScope.chunks(Objects.requireNonNull(allowedProjects), ProjectId::value, 1)) {
                bindScope(jdbc.sql(sql), null, milestoneId, chunk)
                        .query((rs, _) -> Map.entry(rs.getObject("bucket", LocalDate.class), rs.getLong("n"))).list()
                        .forEach(e -> counts.merge(e.getKey(), e.getValue(), Long::sum));
            }
            return new LinkedHashMap<>(counts);
        }
        Map<LocalDate, Long> counts = new LinkedHashMap<>();
        bindScope(jdbc.sql(sql), project, milestoneId, null)
                .query((rs, _) -> Map.entry(rs.getObject("bucket", LocalDate.class), rs.getLong("n"))).list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        return counts;
    }

    private static void appendItemScope(StringBuilder sql, @Nullable ProjectId project, @Nullable String milestoneId,
            HistoryEntity entity, @Nullable Set<ProjectId> allowedProjects) {
        if (project != null) {
            sql.append(" WHERE project_id = :project");
            MilestoneRepository.appendItemFilter(sql, milestoneId, entity);
        } else if (allowedProjects != null) {
            sql.append(" WHERE project_id IN (:allowedProjects)");
        }
    }

    private static void appendCriterionScope(StringBuilder sql, @Nullable ProjectId project,
            @Nullable String milestoneId, @Nullable Set<ProjectId> allowedProjects) {
        if (milestoneId != null) {
            sql.append(" WHERE c.project_id = :project AND c.milestone_id = :milestoneId");
        } else if (project != null) {
            sql.append(" WHERE c.project_id = :project AND ").append(MilestoneRepository.CRITERION_NOT_ARCHIVED);
        } else if (allowedProjects != null) {
            sql.append(" WHERE c.project_id IN (:allowedProjects) AND ")
                    .append(MilestoneRepository.CRITERION_NOT_ARCHIVED);
        } else {
            sql.append(" WHERE ").append(MilestoneRepository.CRITERION_NOT_ARCHIVED);
        }
    }

    private static JdbcClient.StatementSpec bindScope(JdbcClient.StatementSpec spec, @Nullable ProjectId project,
            @Nullable String milestoneId, @Nullable List<String> allowedChunk) {
        if (project != null) {
            spec = spec.param("project", project.value());
        } else if (allowedChunk != null) {
            spec = spec.param("allowedProjects", allowedChunk);
        }
        return MilestoneRepository.bindItemFilter(spec, milestoneId);
    }

    private static void requireProjectForMilestone(@Nullable ProjectId project, @Nullable String milestoneId) {
        if (milestoneId != null && project == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
    }
}
