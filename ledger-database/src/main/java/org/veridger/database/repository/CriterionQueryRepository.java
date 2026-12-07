// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * Milestone criterion lists ordered by {@code id DESC} in keyset pages ({@code id < ?}).
 */
@Repository
public class CriterionQueryRepository {

    /** Optional filters. {@code archived == null} includes criteria from archived and non-archived milestones. */
    public record Filter(CriterionState state, String milestoneId, Boolean archived) {
        public Filter(CriterionState state, String milestoneId, boolean archived) {
            this(state, milestoneId, Boolean.valueOf(archived));
        }

        public Filter(CriterionState state, String milestoneId) {
            this(state, milestoneId, Boolean.FALSE);
        }

        public static final Filter NONE = new Filter(null, null, Boolean.FALSE);
    }

    /** Columns shown in a milestone criterion list; the milestone by its current name and its id. */
    public record CriterionSummary(CriterionId id, String milestone, String milestoneId, String goalLabel, String code,
            String criterionText, CriterionState state, long version, Instant createdAt, Instant updatedAt) {
    }

    /** The date may be absent for criteria without a history row. */
    public record Position(Instant at, CriterionId id) {
    }

    /** Per-milestone criterion counts grouped by state; the milestone by its current name and its id. */
    public record MilestoneRollup(String milestoneId, String milestone, long total, long met, long completed, long active, long planned,
            long notMet, long unknown) {
    }

    /** Linked issue, specification, and task counts for one criterion. */
    public record LinkCounts(long issues, long specs, long tasks) {
        public static final LinkCounts ZERO = new LinkCounts(0L, 0L, 0L);
    }

    private static final int MAX_IN_CLAUSE = 1000;

    private static final String CRITERION_DATES = "(SELECT MIN(CASE WHEN h.op IN ('CREATE', 'IMPORT') "
            + "THEN h.occurred_at END) FROM history h WHERE h.entity = 'CRITERION' AND h.entity_id = c.id) "
            + "AS created_at, (SELECT MAX(h.occurred_at) FROM history h WHERE h.entity = 'CRITERION' "
            + "AND h.entity_id = c.id) AS updated_at ";
    /** The current name of the milestone of criterion {@code c}: the criterion keeps only the milestone id. */
    static final String MILESTONE_NAME = "(SELECT m.name FROM milestone m WHERE m.project_id = c.project_id "
            + "AND m.id = c.milestone_id)";

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public CriterionQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<CriterionSummary> page(ProjectId project, Filter filter, MaxRows maxRows, CriterionId after) {
        return page(project, filter, maxRows, DateQuery.NONE, after == null ? null : new Position(null, after));
    }

    public KeysetPage<CriterionSummary> page(ProjectId project, Filter filter, MaxRows maxRows, DateQuery dates,
            Position after) {
        StringBuilder sql = new StringBuilder("SELECT c.id, " + MILESTONE_NAME + " AS milestone_name, c.milestone_id, "
                + "c.goal_label, c.code, c.criterion_text, c.state, c.version, "
                + (isDated(dates) ? "dates.created_at, dates.updated_at " : CRITERION_DATES));
        appendMatching(sql, filter, dates, isDated(dates));
        if (dates.sort() != null) {
            if (after != null) {
                dates.appendSeek(sql, "c.id", after.at(), true);
            }
            dates.appendOrder(sql, "c.id", true);
        } else {
            if (after != null) {
                sql.append(" AND c.id < :after");
            }
            sql.append(" ORDER BY c.id DESC");
        }
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count"))
                .param("row_count", maxRows.value() + 1), project, filter, dates);
        if (after != null) {
            spec = dates.sort() == null ? spec.param("after", after.id().value())
                    : dates.bindSeek(spec, after.at(), after.id().value());
        }
        List<CriterionSummary> fetched = spec.query((rs, n) -> new CriterionSummary(
                CriterionId.of(rs.getString("id")), rs.getString("milestone_name"), rs.getString("milestone_id"),
                rs.getString("goal_label"),
                rs.getString("code"), rs.getString("criterion_text"), CriterionState.valueOf(rs.getString("state")),
                rs.getLong("version"), UtcTime.read(rs, "created_at"), UtcTime.read(rs, "updated_at"))).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    public long count(ProjectId project, Filter filter, DateQuery dates) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) ");
        appendMatching(sql, filter, dates, dates.from() != null || dates.until() != null);
        return bindMatching(jdbc.sql(sql.toString()), project, filter, dates)
                .query(Long.class).single();
    }

    private static boolean isDated(DateQuery dates) {
        return dates.sort() != null || dates.from() != null || dates.until() != null;
    }

    private static void appendMatching(StringBuilder sql, Filter filter, DateQuery dates, boolean joinDates) {
        if (joinDates) {
            sql.append("FROM milestone_criterion c "
                    + "LEFT JOIN (SELECT h.entity_id, "
                    + "MIN(CASE WHEN h.op IN ('CREATE', 'IMPORT') THEN h.occurred_at END) AS created_at, "
                    + "MAX(h.occurred_at) AS updated_at "
                    + "FROM history h WHERE h.entity = 'CRITERION' AND h.entity_id IN "
                    + "(SELECT c.id FROM milestone_criterion c WHERE c.project_id = :project");
            appendFilterConditions(sql, filter);
            sql.append(") GROUP BY h.entity_id) dates ON dates.entity_id = c.id ");
        } else {
            sql.append("FROM milestone_criterion c ");
        }
        sql.append("WHERE c.project_id = :project");
        appendFilterConditions(sql, filter);
        dates.appendRange(sql);
    }

    private static void appendFilterConditions(StringBuilder sql, Filter filter) {
        if (filter.archived() != null) {
            sql.append(" AND ").append(filter.archived() ? MilestoneRepository.CRITERION_ARCHIVED
                    : MilestoneRepository.CRITERION_NOT_ARCHIVED);
        }
        if (filter.state() != null) {
            sql.append(" AND c.state = :state");
        }
        if (filter.milestoneId() != null) {
            sql.append(" AND c.milestone_id = :milestoneId");
        }
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates) {
        spec = spec.param("project", project.value());
        if (filter.state() != null) {
            spec = spec.param("state", filter.state().name());
        }
        if (filter.milestoneId() != null) {
            spec = spec.param("milestoneId", filter.milestoneId());
        }
        return dates.bindRange(spec);
    }

    /**
     * Per-milestone readiness rollups for a project, the most recent milestone first (by sort order).
     */
    public List<MilestoneRollup> milestoneRollups(ProjectId project) {
        return milestoneRollups(project, Boolean.FALSE, null);
    }

    /**
     * Per-milestone readiness rollups of one side of the archive, or of both when {@code archived} is null (as the
     * {@link Filter} of the criteria list: a milestone named explicitly is rolled up whatever its lifecycle).
     */
    public List<MilestoneRollup> milestoneRollups(ProjectId project, Boolean archived, String milestoneId) {
        Map<String, long[]> buckets = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        StringBuilder sql = new StringBuilder("SELECT c.milestone_id, ms.name, ms.sort_order, c.state, COUNT(*) AS cnt "
                + "FROM milestone_criterion c JOIN milestone ms ON ms.project_id = c.project_id AND ms.id = c.milestone_id "
                + "WHERE c.project_id = :project");
        if (archived != null) {
            sql.append(" AND ").append(archived ? MilestoneRepository.CRITERION_ARCHIVED
                    : MilestoneRepository.CRITERION_NOT_ARCHIVED);
        }
        if (milestoneId != null) {
            sql.append(" AND c.milestone_id = :milestoneId");
        }
        sql.append(" GROUP BY c.milestone_id, ms.name, ms.sort_order, c.state ORDER BY ms.sort_order DESC, c.state");
        JdbcClient.StatementSpec stmt = jdbc.sql(sql.toString()).param("project", project.value());
        if (milestoneId != null) {
            stmt = stmt.param("milestoneId", milestoneId);
        }
        stmt.query(rs -> {
            String milestone = rs.getString("milestone_id");
            names.put(milestone, rs.getString("name"));
            CriterionState state = CriterionState.valueOf(rs.getString("state"));
            long count = rs.getLong("cnt");
            long[] counts = buckets.computeIfAbsent(milestone, k -> new long[6]);
            int idx = switch (state) {
                case MET -> 0;
                case COMPLETED -> 1;
                case ACTIVE -> 2;
                case PLANNED -> 3;
                case NOT_MET -> 4;
                case UNKNOWN -> 5;
            };
            counts[idx] += count;
        });
        List<MilestoneRollup> out = new ArrayList<>(buckets.size());
        for (Map.Entry<String, long[]> entry : buckets.entrySet()) {
            long[] c = entry.getValue();
            long total = c[0] + c[1] + c[2] + c[3] + c[4] + c[5];
            out.add(new MilestoneRollup(entry.getKey(), names.get(entry.getKey()), total, c[0], c[1], c[2], c[3], c[4], c[5]));
        }
        return out;
    }

    /**
     * Batched counts of linked issues, specifications, and tasks for a page of criterion ids.
     */
    public Map<String, LinkCounts> linkCounts(Collection<String> criterionIds) {
        if (criterionIds == null || criterionIds.isEmpty()) {
            return Map.of();
        }
        List<String> distinct = new ArrayList<>(new LinkedHashSet<>(criterionIds));
        Set<String> asked = new HashSet<>(distinct);
        Map<String, LinkCounts> out = new HashMap<>();
        for (int from = 0; from < distinct.size(); from += MAX_IN_CLAUSE) {
            List<String> batch = distinct.subList(from, Math.min(from + MAX_IN_CLAUSE, distinct.size()));
            jdbc.sql("SELECT criterion_id, COUNT(issue_id) AS issue_cnt, COUNT(spec_id) AS spec_cnt, "
                    + "COUNT(task_id) AS task_cnt FROM criterion_link WHERE criterion_id IN (:ids) "
                    + "GROUP BY criterion_id")
                    .param("ids", batch)
                    .query(rs -> {
                        String id = rs.getString("criterion_id");
                        if (asked.contains(id)) {
                            out.put(id, new LinkCounts(rs.getLong("issue_cnt"), rs.getLong("spec_cnt"),
                                    rs.getLong("task_cnt")));
                        }
                    });
        }
        return out;
    }
}
