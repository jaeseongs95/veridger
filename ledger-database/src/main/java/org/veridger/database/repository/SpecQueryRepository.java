// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Specification lists, newest first, in keyset pages ({@code created_at < ? OR (created_at = ? AND id < ?)}).
 */
@Repository
public class SpecQueryRepository {

    /** Optional filters; {@code owner} is the exact owner id, {@code attention} a spec attention kind. */
    public record Filter(@Nullable SpecStatus status, @Nullable SpecId parentId, @Nullable String priority,
            @Nullable String owner, @Nullable AttentionKind attention) {
        public static final Filter NONE = new Filter(null, null, null, null, null);
    }

    /** Position after the last row of a page. */
    public record Position(Instant at, SpecId id) {
    }

    private static final String PAGE_SELECT = "SELECT id, parent_id, title, status, priority, owner_actor_id, "
            + "version, created_at, updated_at ";
    private static final String BASE_WHERE = "FROM spec WHERE project_id = :project "
            + "AND (CAST(:status AS VARCHAR) IS NULL OR status = :status) "
            + "AND (CAST(:parentId AS VARCHAR) IS NULL OR parent_id = :parentId) "
            + "AND (CAST(:priority AS VARCHAR) IS NULL OR priority = :priority) "
            + "AND (CAST(:owner AS VARCHAR) IS NULL OR owner_actor_id = :owner) "
            + "AND (CAST(:milestoneId AS VARCHAR) IS NULL OR id IN (SELECT item_id FROM milestone_item "
            + "WHERE project_id = :project AND item_kind = 'spec' AND milestone_id = :milestoneId)) "
            + "AND (CAST(:createdFrom AS TIMESTAMP) IS NULL OR created_at >= :createdFrom) "
            + "AND (CAST(:createdUntil AS TIMESTAMP) IS NULL OR created_at < :createdUntil) "
            + "AND (CAST(:updatedFrom AS TIMESTAMP) IS NULL OR updated_at >= :updatedFrom) "
            + "AND (CAST(:updatedUntil AS TIMESTAMP) IS NULL OR updated_at < :updatedUntil)";
    private static final String ATT_COMPLETED = " AND "
            + AttentionSql.condition(AttentionKind.SPEC_COMPLETED_NOT_VERIFIED, HistoryEntity.SPEC);
    private static final String WHERE_ATT = BASE_WHERE + ATT_COMPLETED;

    private static final String SEEK_CREATED_DESC =
            " AND created_at <= :dateAfter AND (created_at < :dateAfter OR (created_at = :dateAfter AND id < :dateAfterId))";
    private static final String SEEK_CREATED_ASC =
            " AND created_at >= :dateAfter AND (created_at > :dateAfter OR (created_at = :dateAfter AND id > :dateAfterId))";
    private static final String SEEK_UPDATED_DESC =
            " AND updated_at <= :dateAfter AND (updated_at < :dateAfter OR (updated_at = :dateAfter AND id < :dateAfterId))";
    private static final String SEEK_UPDATED_ASC =
            " AND updated_at >= :dateAfter AND (updated_at > :dateAfter OR (updated_at = :dateAfter AND id > :dateAfterId))";
    private static final String ORDER_CREATED_DESC = " ORDER BY created_at DESC, id DESC";
    private static final String ORDER_CREATED_ASC = " ORDER BY created_at ASC, id ASC";
    private static final String ORDER_UPDATED_DESC = " ORDER BY updated_at DESC, id DESC";
    private static final String ORDER_UPDATED_ASC = " ORDER BY updated_at ASC, id ASC";

    private static final String PAGE_CREATED_DESC = PAGE_SELECT + BASE_WHERE + ORDER_CREATED_DESC;
    private static final String PAGE_CREATED_DESC_AFTER = PAGE_SELECT + BASE_WHERE + SEEK_CREATED_DESC + ORDER_CREATED_DESC;
    private static final String PAGE_CREATED_ASC = PAGE_SELECT + BASE_WHERE + ORDER_CREATED_ASC;
    private static final String PAGE_CREATED_ASC_AFTER = PAGE_SELECT + BASE_WHERE + SEEK_CREATED_ASC + ORDER_CREATED_ASC;
    private static final String PAGE_UPDATED_DESC = PAGE_SELECT + BASE_WHERE + ORDER_UPDATED_DESC;
    private static final String PAGE_UPDATED_DESC_AFTER = PAGE_SELECT + BASE_WHERE + SEEK_UPDATED_DESC + ORDER_UPDATED_DESC;
    private static final String PAGE_UPDATED_ASC = PAGE_SELECT + BASE_WHERE + ORDER_UPDATED_ASC;
    private static final String PAGE_UPDATED_ASC_AFTER = PAGE_SELECT + BASE_WHERE + SEEK_UPDATED_ASC + ORDER_UPDATED_ASC;

    private static final String PAGE_ATT_CREATED_DESC = PAGE_SELECT + WHERE_ATT + ORDER_CREATED_DESC;
    private static final String PAGE_ATT_CREATED_DESC_AFTER = PAGE_SELECT + WHERE_ATT + SEEK_CREATED_DESC + ORDER_CREATED_DESC;
    private static final String PAGE_ATT_CREATED_ASC = PAGE_SELECT + WHERE_ATT + ORDER_CREATED_ASC;
    private static final String PAGE_ATT_CREATED_ASC_AFTER = PAGE_SELECT + WHERE_ATT + SEEK_CREATED_ASC + ORDER_CREATED_ASC;
    private static final String PAGE_ATT_UPDATED_DESC = PAGE_SELECT + WHERE_ATT + ORDER_UPDATED_DESC;
    private static final String PAGE_ATT_UPDATED_DESC_AFTER = PAGE_SELECT + WHERE_ATT + SEEK_UPDATED_DESC + ORDER_UPDATED_DESC;
    private static final String PAGE_ATT_UPDATED_ASC = PAGE_SELECT + WHERE_ATT + ORDER_UPDATED_ASC;
    private static final String PAGE_ATT_UPDATED_ASC_AFTER = PAGE_SELECT + WHERE_ATT + SEEK_UPDATED_ASC + ORDER_UPDATED_ASC;

    private static final String COUNT_BASE = "SELECT COUNT(*) " + BASE_WHERE;
    private static final String COUNT_ATT = "SELECT COUNT(*) " + WHERE_ATT;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public SpecQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<SpecSummary> page(ProjectId project, Filter filter, MaxRows maxRows, @Nullable Position after) {
        return page(project, filter, maxRows, DateQuery.NONE, after);
    }

    public KeysetPage<SpecSummary> page(ProjectId project, Filter filter, MaxRows maxRows, DateQuery dates,
            @Nullable Position after) {
        return page(project, filter, maxRows, dates, after, null);
    }

    public KeysetPage<SpecSummary> page(ProjectId project, Filter filter, MaxRows maxRows, DateQuery dates,
            @Nullable Position after, @Nullable String milestoneId) {
        DateQuery order = dates.defaultOrder(DateQuery.Column.CREATED, false);
        String sql = pageSql(filter.attention(), order, after != null);
        JdbcClient.StatementSpec stmt = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows.value() + 1), project, filter, dates, milestoneId);
        if (after != null) {
            stmt = order.bindSeek(stmt, after.at(), after.id().value());
        }
        List<SpecSummary> fetched = stmt.query((rs, n) -> {
            String rawParent = rs.getString("parent_id");
            return new SpecSummary(SpecId.of(rs.getString("id")), rawParent == null ? null : SpecId.of(rawParent),
                    rs.getString("title"), SpecStatus.valueOf(rs.getString("status")), rs.getString("priority"),
                    rs.getString("owner_actor_id"), rs.getLong("version"),
                    Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                    Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
        }).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    public long count(ProjectId project, Filter filter, DateQuery dates, @Nullable String milestoneId) {
        String sql = requireSpecAttention(filter.attention()) ? COUNT_ATT : COUNT_BASE;
        return bindMatching(jdbc.sql(sql), project, filter, dates, milestoneId)
                .query(Long.class).single();
    }

    private static boolean requireSpecAttention(@Nullable AttentionKind attention) {
        if (attention == null) {
            return false;
        }
        if (attention != AttentionKind.SPEC_COMPLETED_NOT_VERIFIED) {
            throw new IllegalArgumentException("not a spec attention kind: " + attention);
        }
        return true;
    }

    private static String pageSql(@Nullable AttentionKind attention, DateQuery order, boolean hasAfter) {
        boolean withAttention = requireSpecAttention(attention);
        DateQuery.Column sort = Objects.requireNonNull(order.sort());
        boolean updated = switch (sort) {
            case CREATED -> false;
            case UPDATED -> true;
            case OCCURRED -> throw new IllegalArgumentException("unsupported spec sort column: " + sort);
        };
        int key = (withAttention ? 8 : 0) | (updated ? 4 : 0) | (order.ascending() ? 2 : 0) | (hasAfter ? 1 : 0);
        return switch (key) {
            case 0 -> PAGE_CREATED_DESC;
            case 1 -> PAGE_CREATED_DESC_AFTER;
            case 2 -> PAGE_CREATED_ASC;
            case 3 -> PAGE_CREATED_ASC_AFTER;
            case 4 -> PAGE_UPDATED_DESC;
            case 5 -> PAGE_UPDATED_DESC_AFTER;
            case 6 -> PAGE_UPDATED_ASC;
            case 7 -> PAGE_UPDATED_ASC_AFTER;
            case 8 -> PAGE_ATT_CREATED_DESC;
            case 9 -> PAGE_ATT_CREATED_DESC_AFTER;
            case 10 -> PAGE_ATT_CREATED_ASC;
            case 11 -> PAGE_ATT_CREATED_ASC_AFTER;
            case 12 -> PAGE_ATT_UPDATED_DESC;
            case 13 -> PAGE_ATT_UPDATED_DESC_AFTER;
            case 14 -> PAGE_ATT_UPDATED_ASC;
            case 15 -> PAGE_ATT_UPDATED_ASC_AFTER;
            default -> throw new IllegalStateException("unreachable spec query mask");
        };
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec stmt, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        Instant createdFrom = dates.field() == DateQuery.Column.CREATED ? dates.from() : null;
        Instant createdUntil = dates.field() == DateQuery.Column.CREATED ? dates.until() : null;
        Instant updatedFrom = dates.field() == DateQuery.Column.UPDATED ? dates.from() : null;
        Instant updatedUntil = dates.field() == DateQuery.Column.UPDATED ? dates.until() : null;
        if ((dates.from() != null || dates.until() != null) && dates.field() == DateQuery.Column.OCCURRED) {
            throw new IllegalArgumentException("unsupported spec date column: " + dates.field());
        }
        SpecStatus status = filter.status();
        SpecId parentId = filter.parentId();
        return StateParameters.bind(stmt.param("project", project.value()))
                .param("status", status == null ? null : status.name(), Types.VARCHAR)
                .param("parentId", parentId == null ? null : parentId.value(), Types.VARCHAR)
                .param("priority", filter.priority(), Types.VARCHAR)
                .param("owner", filter.owner(), Types.VARCHAR)
                .param("milestoneId", milestoneId, Types.VARCHAR)
                .param("createdFrom", UtcTime.toDb(createdFrom), Types.TIMESTAMP)
                .param("createdUntil", UtcTime.toDb(createdUntil), Types.TIMESTAMP)
                .param("updatedFrom", UtcTime.toDb(updatedFrom), Types.TIMESTAMP)
                .param("updatedUntil", UtcTime.toDb(updatedUntil), Types.TIMESTAMP);
    }

}
