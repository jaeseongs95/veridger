// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * Milestone criterion lists ordered by {@code id DESC} in keyset pages ({@code id < ?}).
 */
@Repository
public class CriterionQueryRepository {

    /** Optional filters. {@code archived == null} includes criteria from archived and non-archived milestones. */
    public record Filter(@Nullable CriterionState state, @Nullable String milestoneId, @Nullable Boolean archived) {
        public Filter(@Nullable CriterionState state, @Nullable String milestoneId, boolean archived) {
            this(state, milestoneId, Boolean.valueOf(archived));
        }

        public Filter(@Nullable CriterionState state, @Nullable String milestoneId) {
            this(state, milestoneId, Boolean.FALSE);
        }

        public static final Filter NONE = new Filter(null, null, Boolean.FALSE);
    }

    /** Columns shown in a milestone criterion list; the milestone by its current name and its id. */
    public record CriterionSummary(CriterionId id, @Nullable String milestone, String milestoneId,
            @Nullable String goalLabel, @Nullable String code, String criterionText, CriterionState state,
            long version, @Nullable Instant createdAt, @Nullable Instant updatedAt) {
    }

    /** The date may be absent for criteria without a history row. */
    public record Position(@Nullable Instant at, CriterionId id) {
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

    private static final String CRITERION = StateParameters.of(HistoryEntity.CRITERION);
    private static final String CREATIONS = StateParameters.of(HistoryOp.CREATE, HistoryOp.IMPORT);

    private static final String CRITERION_DATES = "(SELECT MIN(CASE WHEN h.op IN (" + CREATIONS + ") "
            + "THEN h.occurred_at END) FROM history h WHERE h.entity = " + CRITERION + " AND h.entity_id = c.id) "
            + "AS created_at, (SELECT MAX(h.occurred_at) FROM history h WHERE h.entity = " + CRITERION + " "
            + "AND h.entity_id = c.id) AS updated_at ";
    /** The current name of the milestone of criterion {@code c}: the criterion keeps only the milestone id. */
    static final String MILESTONE_NAME = "(SELECT m.name FROM milestone m WHERE m.project_id = c.project_id "
            + "AND m.id = c.milestone_id)";

    private static final String PAGE_SELECT_UNDATED = "SELECT c.id, " + MILESTONE_NAME
            + " AS milestone_name, c.milestone_id, c.goal_label, c.code, c.criterion_text, c.state, c.version, "
            + CRITERION_DATES;
    private static final String PAGE_SELECT_DATED = "SELECT c.id, " + MILESTONE_NAME
            + " AS milestone_name, c.milestone_id, c.goal_label, c.code, c.criterion_text, c.state, c.version, "
            + "dates.created_at, dates.updated_at ";
    private static final String ARCHIVED_FILTER =
            " AND (CAST(:archived AS INTEGER) IS NULL OR (:archived = 1 AND " + MilestoneRepository.CRITERION_ARCHIVED
                    + ") OR (:archived = 0 AND " + MilestoneRepository.CRITERION_NOT_ARCHIVED + "))";
    private static final String DATE_RANGE =
            " AND (CAST(:createdFrom AS TIMESTAMP) IS NULL OR dates.created_at >= :createdFrom)"
                    + " AND (CAST(:createdUntil AS TIMESTAMP) IS NULL OR dates.created_at < :createdUntil)"
                    + " AND (CAST(:updatedFrom AS TIMESTAMP) IS NULL OR dates.updated_at >= :updatedFrom)"
                    + " AND (CAST(:updatedUntil AS TIMESTAMP) IS NULL OR dates.updated_at < :updatedUntil)";

    private static String datedFrom(String filterCond) {
        return "FROM milestone_criterion c "
                + "LEFT JOIN (SELECT h.entity_id, "
                + "MIN(CASE WHEN h.op IN (" + CREATIONS + ") THEN h.occurred_at END) AS created_at, "
                + "MAX(h.occurred_at) AS updated_at "
                + "FROM history h WHERE h.entity = " + CRITERION + " AND h.entity_id IN "
                + "(SELECT c.id FROM milestone_criterion c WHERE c.project_id = :project" + filterCond
                + ") GROUP BY h.entity_id) dates ON dates.entity_id = c.id "
                + "WHERE c.project_id = :project" + filterCond + DATE_RANGE;
    }

    private static String undatedFrom(String filterCond) {
        return "FROM milestone_criterion c WHERE c.project_id = :project" + filterCond;
    }

    private enum FilterShape {
        NONE(ARCHIVED_FILTER),
        STATE(ARCHIVED_FILTER + " AND c.state = :state"),
        MILESTONE(ARCHIVED_FILTER + " AND c.milestone_id = :milestoneId"),
        STATE_MILESTONE(ARCHIVED_FILTER + " AND c.state = :state AND c.milestone_id = :milestoneId");

        final String countUndated;
        final String countDated;
        final String pageUndatedFirst;
        final String pageUndatedAfter;
        final String pageDatedDefaultFirst;
        final String pageDatedDefaultAfter;
        final String pageCreatedDescFirst;
        final String pageCreatedDescAfterNull;
        final String pageCreatedDescAfterAt;
        final String pageCreatedAscFirst;
        final String pageCreatedAscAfterNull;
        final String pageCreatedAscAfterAt;
        final String pageUpdatedDescFirst;
        final String pageUpdatedDescAfterNull;
        final String pageUpdatedDescAfterAt;
        final String pageUpdatedAscFirst;
        final String pageUpdatedAscAfterNull;
        final String pageUpdatedAscAfterAt;

        FilterShape(String filterCond) {
            String undated = undatedFrom(filterCond);
            String dated = datedFrom(filterCond);
            this.countUndated = "SELECT COUNT(*) " + undated;
            this.countDated = "SELECT COUNT(*) " + dated;
            this.pageUndatedFirst = PAGE_SELECT_UNDATED + undated + " ORDER BY c.id DESC";
            this.pageUndatedAfter = PAGE_SELECT_UNDATED + undated + " AND c.id < :after ORDER BY c.id DESC";
            this.pageDatedDefaultFirst = PAGE_SELECT_DATED + dated + " ORDER BY c.id DESC";
            this.pageDatedDefaultAfter = PAGE_SELECT_DATED + dated + " AND c.id < :after ORDER BY c.id DESC";
            this.pageCreatedDescFirst = PAGE_SELECT_DATED + dated
                    + " ORDER BY CASE WHEN created_at IS NULL THEN 1 ELSE 0 END, created_at DESC, c.id DESC";
            this.pageCreatedDescAfterNull = PAGE_SELECT_DATED + dated
                    + " AND created_at IS NULL AND c.id < :dateAfterId"
                    + " ORDER BY CASE WHEN created_at IS NULL THEN 1 ELSE 0 END, created_at DESC, c.id DESC";
            this.pageCreatedDescAfterAt = PAGE_SELECT_DATED + dated
                    + " AND (created_at < :dateAfter OR (created_at = :dateAfter AND c.id < :dateAfterId) OR created_at IS NULL)"
                    + " ORDER BY CASE WHEN created_at IS NULL THEN 1 ELSE 0 END, created_at DESC, c.id DESC";
            this.pageCreatedAscFirst = PAGE_SELECT_DATED + dated
                    + " ORDER BY CASE WHEN created_at IS NULL THEN 1 ELSE 0 END, created_at ASC, c.id ASC";
            this.pageCreatedAscAfterNull = PAGE_SELECT_DATED + dated
                    + " AND created_at IS NULL AND c.id > :dateAfterId"
                    + " ORDER BY CASE WHEN created_at IS NULL THEN 1 ELSE 0 END, created_at ASC, c.id ASC";
            this.pageCreatedAscAfterAt = PAGE_SELECT_DATED + dated
                    + " AND (created_at > :dateAfter OR (created_at = :dateAfter AND c.id > :dateAfterId) OR created_at IS NULL)"
                    + " ORDER BY CASE WHEN created_at IS NULL THEN 1 ELSE 0 END, created_at ASC, c.id ASC";
            this.pageUpdatedDescFirst = PAGE_SELECT_DATED + dated
                    + " ORDER BY CASE WHEN updated_at IS NULL THEN 1 ELSE 0 END, updated_at DESC, c.id DESC";
            this.pageUpdatedDescAfterNull = PAGE_SELECT_DATED + dated
                    + " AND updated_at IS NULL AND c.id < :dateAfterId"
                    + " ORDER BY CASE WHEN updated_at IS NULL THEN 1 ELSE 0 END, updated_at DESC, c.id DESC";
            this.pageUpdatedDescAfterAt = PAGE_SELECT_DATED + dated
                    + " AND (updated_at < :dateAfter OR (updated_at = :dateAfter AND c.id < :dateAfterId) OR updated_at IS NULL)"
                    + " ORDER BY CASE WHEN updated_at IS NULL THEN 1 ELSE 0 END, updated_at DESC, c.id DESC";
            this.pageUpdatedAscFirst = PAGE_SELECT_DATED + dated
                    + " ORDER BY CASE WHEN updated_at IS NULL THEN 1 ELSE 0 END, updated_at ASC, c.id ASC";
            this.pageUpdatedAscAfterNull = PAGE_SELECT_DATED + dated
                    + " AND updated_at IS NULL AND c.id > :dateAfterId"
                    + " ORDER BY CASE WHEN updated_at IS NULL THEN 1 ELSE 0 END, updated_at ASC, c.id ASC";
            this.pageUpdatedAscAfterAt = PAGE_SELECT_DATED + dated
                    + " AND (updated_at > :dateAfter OR (updated_at = :dateAfter AND c.id > :dateAfterId) OR updated_at IS NULL)"
                    + " ORDER BY CASE WHEN updated_at IS NULL THEN 1 ELSE 0 END, updated_at ASC, c.id ASC";
        }

        static FilterShape of(Filter filter) {
            if (filter.state() != null && filter.milestoneId() != null) {
                return STATE_MILESTONE;
            }
            if (filter.state() != null) {
                return STATE;
            }
            return filter.milestoneId() != null ? MILESTONE : NONE;
        }
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public CriterionQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<CriterionSummary> page(ProjectId project, Filter filter, MaxRows maxRows,
            @Nullable CriterionId after) {
        return page(project, filter, maxRows, DateQuery.NONE, after == null ? null : new Position(null, after));
    }

    public KeysetPage<CriterionSummary> page(ProjectId project, Filter filter, MaxRows maxRows, DateQuery dates,
            @Nullable Position after) {
        boolean dated = isDated(dates);
        FilterShape shape = FilterShape.of(filter);
        DateQuery.Column sort = dates.sort();
        String sql;
        if (!dated) {
            sql = after == null ? shape.pageUndatedFirst : shape.pageUndatedAfter;
        } else if (sort == null) {
            sql = after == null ? shape.pageDatedDefaultFirst : shape.pageDatedDefaultAfter;
        } else {
            boolean updated = switch (sort) {
                case CREATED -> false;
                case UPDATED -> true;
                case OCCURRED -> throw new IllegalArgumentException("unsupported criterion sort column: " + sort);
            };
            int seek = after == null ? 0 : after.at() == null ? 1 : 2;
            sql = switch ((updated ? 6 : 0) + (dates.ascending() ? 3 : 0) + seek) {
                case 0 -> shape.pageCreatedDescFirst;
                case 1 -> shape.pageCreatedDescAfterNull;
                case 2 -> shape.pageCreatedDescAfterAt;
                case 3 -> shape.pageCreatedAscFirst;
                case 4 -> shape.pageCreatedAscAfterNull;
                case 5 -> shape.pageCreatedAscAfterAt;
                case 6 -> shape.pageUpdatedDescFirst;
                case 7 -> shape.pageUpdatedDescAfterNull;
                case 8 -> shape.pageUpdatedDescAfterAt;
                case 9 -> shape.pageUpdatedAscFirst;
                case 10 -> shape.pageUpdatedAscAfterNull;
                case 11 -> shape.pageUpdatedAscAfterAt;
                default -> throw new IllegalStateException("unreachable criterion order key");
            };
        }
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows.value() + 1), project, filter, dates, dated);
        if (after != null) {
            spec = dates.sort() == null ? spec.param("after", after.id().value())
                    : dates.bindSeek(spec, after.at(), after.id().value());
        }
        List<CriterionSummary> fetched = spec.query((rs, _) -> new CriterionSummary(
                CriterionId.of(rs.getString("id")), rs.getString("milestone_name"), rs.getString("milestone_id"),
                rs.getString("goal_label"),
                rs.getString("code"), rs.getString("criterion_text"), CriterionState.valueOf(rs.getString("state")),
                rs.getLong("version"), UtcTime.read(rs, "created_at"), UtcTime.read(rs, "updated_at"))).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    public long count(ProjectId project, Filter filter, DateQuery dates) {
        boolean joinDates = dates.from() != null || dates.until() != null;
        FilterShape shape = FilterShape.of(filter);
        String sql = joinDates ? shape.countDated : shape.countUndated;
        return bindMatching(jdbc.sql(sql), project, filter, dates, joinDates)
                .query(Long.class).single();
    }

    private static boolean isDated(DateQuery dates) {
        return dates.sort() != null || dates.from() != null || dates.until() != null;
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates, boolean joinDates) {
        Integer archived = filter.archived() == null ? null : filter.archived() ? 1 : 0;
        spec = spec.param("project", project.value()).param("archived", archived, Types.INTEGER);
        if (filter.state() != null) {
            spec = spec.param("state", filter.state().name());
        }
        if (filter.milestoneId() != null) {
            spec = spec.param("milestoneId", filter.milestoneId());
        }
        if (joinDates) {
            if ((dates.from() != null || dates.until() != null) && dates.field() == DateQuery.Column.OCCURRED) {
                throw new IllegalArgumentException("unsupported criterion date column: " + dates.field());
            }
            Instant createdFrom = dates.field() == DateQuery.Column.CREATED ? dates.from() : null;
            Instant createdUntil = dates.field() == DateQuery.Column.CREATED ? dates.until() : null;
            Instant updatedFrom = dates.field() == DateQuery.Column.UPDATED ? dates.from() : null;
            Instant updatedUntil = dates.field() == DateQuery.Column.UPDATED ? dates.until() : null;
            spec = spec.param("createdFrom", UtcTime.toDb(createdFrom), Types.TIMESTAMP)
                    .param("createdUntil", UtcTime.toDb(createdUntil), Types.TIMESTAMP)
                    .param("updatedFrom", UtcTime.toDb(updatedFrom), Types.TIMESTAMP)
                    .param("updatedUntil", UtcTime.toDb(updatedUntil), Types.TIMESTAMP);
        }
        return spec;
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
    public List<MilestoneRollup> milestoneRollups(ProjectId project, @Nullable Boolean archived,
            @Nullable String milestoneId) {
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
            long[] counts = buckets.computeIfAbsent(milestone, _ -> new long[6]);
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
            out.add(new MilestoneRollup(entry.getKey(), Objects.requireNonNull(names.get(entry.getKey())), total,
                    c[0], c[1], c[2], c[3], c[4], c[5]));
        }
        return out;
    }

    /**
     * Batched counts of linked issues, specifications, and tasks for a page of criterion ids.
     */
    public Map<String, LinkCounts> linkCounts(@Nullable Collection<String> criterionIds) {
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
