// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;

/**
 * Counts for the statistics tool, of one project (optionally filtered to one milestone) or of the whole ledger.
 */
@Repository
public class StatsQueryRepository {

    private final JdbcClient jdbc;

    public StatsQueryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Issue counts by status and by severity, both from one read of the issues. */
    public record IssueBreakdown(Map<String, Long> byStatus, Map<String, Long> bySeverity) {
    }

    public IssueBreakdown issueBreakdown(ProjectId project) {
        return issueBreakdown(project, null);
    }

    /**
     * Issues by status and by severity with one {@code GROUP BY status, severity}, optionally filtered to one milestone.
     */
    public IssueBreakdown issueBreakdown(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT severity, status, COUNT(*) AS n FROM issue");
        appendItemScope(sql, project, milestoneId, HistoryEntity.ISSUE);
        sql.append(" GROUP BY severity, status ORDER BY severity, status");
        JdbcClient.StatementSpec spec = bindScope(jdbc.sql(sql.toString()), project, milestoneId);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        spec.query(rs -> {
            long n = rs.getLong("n");
            bySeverity.merge(rs.getString("severity"), n, Long::sum);
            byStatus.merge(rs.getString("status"), n, Long::sum);
        });
        return new IssueBreakdown(byStatus, bySeverity);
    }

    public Map<String, Long> specsByStatus(ProjectId project) {
        return specsByStatus(project, null);
    }

    public Map<String, Long> specsByStatus(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT status AS bucket, COUNT(*) AS n FROM spec");
        appendItemScope(sql, project, milestoneId, HistoryEntity.SPEC);
        sql.append(" GROUP BY status ORDER BY status");
        return counts(sql.toString(), project, milestoneId);
    }

    public Map<String, Long> tasksByState(ProjectId project) {
        return tasksByState(project, null);
    }

    public Map<String, Long> tasksByState(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT state AS bucket, COUNT(*) AS n FROM task");
        appendItemScope(sql, project, milestoneId, HistoryEntity.TASK);
        sql.append(" GROUP BY state ORDER BY state");
        return counts(sql.toString(), project, milestoneId);
    }

    public Map<String, Long> criteriaByState(ProjectId project) {
        return criteriaByState(project, null);
    }

    public Map<String, Long> criteriaByState(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT c.state AS bucket, COUNT(*) AS n FROM milestone_criterion c");
        appendCriterionScope(sql, project, milestoneId);
        sql.append(" GROUP BY c.state ORDER BY c.state");
        return counts(sql.toString(), project, milestoneId);
    }

    /** New issues per UTC day, oldest day first. */
    public Map<LocalDate, Long> issuesCreatedPerDay(ProjectId project) {
        return issuesCreatedPerDay(project, null);
    }

    public Map<LocalDate, Long> issuesCreatedPerDay(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT CAST(created_at AS DATE) AS bucket, COUNT(*) AS n FROM issue");
        appendItemScope(sql, project, milestoneId, HistoryEntity.ISSUE);
        sql.append(" GROUP BY CAST(created_at AS DATE) ORDER BY CAST(created_at AS DATE)");
        return perDay(sql.toString(), project, milestoneId);
    }

    /** New specs per UTC day, oldest day first. */
    public Map<LocalDate, Long> specsCreatedPerDay(ProjectId project) {
        return specsCreatedPerDay(project, null);
    }

    public Map<LocalDate, Long> specsCreatedPerDay(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT CAST(created_at AS DATE) AS bucket, COUNT(*) AS n FROM spec");
        appendItemScope(sql, project, milestoneId, HistoryEntity.SPEC);
        sql.append(" GROUP BY CAST(created_at AS DATE) ORDER BY CAST(created_at AS DATE)");
        return perDay(sql.toString(), project, milestoneId);
    }

    /** New tasks per UTC day, oldest day first. */
    public Map<LocalDate, Long> tasksCreatedPerDay(ProjectId project) {
        return tasksCreatedPerDay(project, null);
    }

    public Map<LocalDate, Long> tasksCreatedPerDay(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT CAST(created_at AS DATE) AS bucket, COUNT(*) AS n FROM task");
        appendItemScope(sql, project, milestoneId, HistoryEntity.TASK);
        sql.append(" GROUP BY CAST(created_at AS DATE) ORDER BY CAST(created_at AS DATE)");
        return perDay(sql.toString(), project, milestoneId);
    }

    /** Single-table issue count for a project (or the whole ledger when {@code project} is null). */
    public long countIssues(ProjectId project) {
        return countIssues(project, null);
    }

    public long countIssues(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM issue");
        appendItemScope(sql, project, milestoneId, HistoryEntity.ISSUE);
        return bindScope(jdbc.sql(sql.toString()), project, milestoneId).query(Long.class).single();
    }

    /** Single-table spec count for a project (or the whole ledger when {@code project} is null). */
    public long countSpecs(ProjectId project) {
        return countSpecs(project, null);
    }

    public long countSpecs(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM spec");
        appendItemScope(sql, project, milestoneId, HistoryEntity.SPEC);
        return bindScope(jdbc.sql(sql.toString()), project, milestoneId).query(Long.class).single();
    }

    /** Single-table task count for a project (or the whole ledger when {@code project} is null). */
    public long countTasks(ProjectId project) {
        return countTasks(project, null);
    }

    public long countTasks(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM task");
        appendItemScope(sql, project, milestoneId, HistoryEntity.TASK);
        return bindScope(jdbc.sql(sql.toString()), project, milestoneId).query(Long.class).single();
    }

    /** Single-table milestone criterion count for a project (or the whole ledger when {@code project} is null). */
    public long countCriteria(ProjectId project) {
        return countCriteria(project, null);
    }

    public long countCriteria(ProjectId project, String milestoneId) {
        requireProjectForMilestone(project, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM milestone_criterion c");
        appendCriterionScope(sql, project, milestoneId);
        return bindScope(jdbc.sql(sql.toString()), project, milestoneId).query(Long.class).single();
    }

    private Map<String, Long> counts(String sql, ProjectId project, String milestoneId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        bindScope(jdbc.sql(sql), project, milestoneId)
                .query((rs, n) -> Map.entry(rs.getString("bucket"), rs.getLong("n"))).list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        return counts;
    }

    private Map<LocalDate, Long> perDay(String sql, ProjectId project, String milestoneId) {
        Map<LocalDate, Long> counts = new LinkedHashMap<>();
        bindScope(jdbc.sql(sql), project, milestoneId)
                .query((rs, n) -> Map.entry(rs.getObject("bucket", LocalDate.class), rs.getLong("n"))).list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        return counts;
    }

    private static void appendItemScope(StringBuilder sql, ProjectId project, String milestoneId, HistoryEntity entity) {
        if (project != null) {
            sql.append(" WHERE project_id = :project");
            MilestoneRepository.appendItemFilter(sql, milestoneId, "id", entity);
        }
    }

    private static void appendCriterionScope(StringBuilder sql, ProjectId project, String milestoneId) {
        if (milestoneId != null) {
            sql.append(" WHERE c.project_id = :project AND c.milestone_id = :milestoneId");
        } else if (project != null) {
            sql.append(" WHERE c.project_id = :project AND ").append(MilestoneRepository.CRITERION_NOT_ARCHIVED);
        } else {
            sql.append(" WHERE ").append(MilestoneRepository.CRITERION_NOT_ARCHIVED);
        }
    }

    private static JdbcClient.StatementSpec bindScope(JdbcClient.StatementSpec spec, ProjectId project,
            String milestoneId) {
        if (project != null) {
            spec = spec.param("project", project.value());
        }
        return MilestoneRepository.bindItemFilter(spec, milestoneId);
    }

    private static void requireProjectForMilestone(ProjectId project, String milestoneId) {
        if (milestoneId != null && project == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
    }
}
