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
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TaskId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Task lists, newest first, in keyset pages ({@code created_at < ? OR (created_at = ? AND id < ?)}); the limit is
 * {@code max + 1} rows in the row-limit clause of the actual product ({@link SqlBuilder}). Values are bind parameters,
 * the SQL is built from fixed fragments.
 */
@Repository
public class TaskQueryRepository {

    /** Optional filters; {@code owner} is the exact owner id, {@code attention} one of the two task kinds. */
    public record Filter(@Nullable TaskState state, @Nullable String owner, @Nullable AttentionKind attention) {
        public static final Filter NONE = new Filter(null, null, null);
    }

    /** The columns a task list shows. */
    public record TaskSummary(TaskId id, String title, TaskState state, @Nullable String ownerActorId, long version,
            Instant createdAt, Instant updatedAt) {
    }

    /** Position after the last row of a page. */
    public record Position(Instant at, TaskId id) {
    }

    private static final String PAGE_SELECT = "SELECT id, title, state, owner_actor_id, version, created_at, "
            + "updated_at ";
    private static final String BASE_WHERE = "FROM task WHERE project_id = :project "
            + "AND (CAST(:state AS VARCHAR) IS NULL OR state = :state) "
            + "AND (CAST(:owner AS VARCHAR) IS NULL OR owner_actor_id = :owner) "
            + "AND (CAST(:milestoneId AS VARCHAR) IS NULL OR id IN (SELECT item_id FROM milestone_item "
            + "WHERE project_id = :project AND item_kind = 'task' AND milestone_id = :milestoneId)) "
            + "AND (CAST(:createdFrom AS TIMESTAMP) IS NULL OR created_at >= :createdFrom) "
            + "AND (CAST(:createdUntil AS TIMESTAMP) IS NULL OR created_at < :createdUntil) "
            + "AND (CAST(:updatedFrom AS TIMESTAMP) IS NULL OR updated_at >= :updatedFrom) "
            + "AND (CAST(:updatedUntil AS TIMESTAMP) IS NULL OR updated_at < :updatedUntil)";
    private static final String ATT_UNKNOWN =
            " AND " + AttentionSql.condition(AttentionKind.TASK_UNKNOWN, HistoryEntity.TASK);
    private static final String ATT_DONE_NOT_VERIFIED =
            " AND " + AttentionSql.condition(AttentionKind.DONE_NOT_VERIFIED, HistoryEntity.TASK);
    private static final String ATT_DONE_TESTS_WAIVED =
            " AND " + AttentionSql.condition(AttentionKind.DONE_TESTS_WAIVED, HistoryEntity.TASK);
    private static final String ATT_DONE_THEN_FAILED =
            " AND " + AttentionSql.condition(AttentionKind.DONE_THEN_FAILED, HistoryEntity.TASK);
    private static final String WHERE_ATT_ANY = BASE_WHERE + " AND ("
            + "(CAST(:attention AS VARCHAR) = 'TASK_UNKNOWN' AND "
            + AttentionSql.condition(AttentionKind.TASK_UNKNOWN, HistoryEntity.TASK) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'DONE_NOT_VERIFIED' AND "
            + AttentionSql.condition(AttentionKind.DONE_NOT_VERIFIED, HistoryEntity.TASK) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'DONE_TESTS_WAIVED' AND "
            + AttentionSql.condition(AttentionKind.DONE_TESTS_WAIVED, HistoryEntity.TASK) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'DONE_THEN_FAILED' AND "
            + AttentionSql.condition(AttentionKind.DONE_THEN_FAILED, HistoryEntity.TASK) + "))";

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

    private static final String PAGE_ATT_CREATED_DESC = PAGE_SELECT + WHERE_ATT_ANY + ORDER_CREATED_DESC;
    private static final String PAGE_ATT_CREATED_DESC_AFTER =
            PAGE_SELECT + WHERE_ATT_ANY + SEEK_CREATED_DESC + ORDER_CREATED_DESC;
    private static final String PAGE_ATT_CREATED_ASC = PAGE_SELECT + WHERE_ATT_ANY + ORDER_CREATED_ASC;
    private static final String PAGE_ATT_CREATED_ASC_AFTER =
            PAGE_SELECT + WHERE_ATT_ANY + SEEK_CREATED_ASC + ORDER_CREATED_ASC;
    private static final String PAGE_ATT_UPDATED_DESC = PAGE_SELECT + WHERE_ATT_ANY + ORDER_UPDATED_DESC;
    private static final String PAGE_ATT_UPDATED_DESC_AFTER =
            PAGE_SELECT + WHERE_ATT_ANY + SEEK_UPDATED_DESC + ORDER_UPDATED_DESC;
    private static final String PAGE_ATT_UPDATED_ASC = PAGE_SELECT + WHERE_ATT_ANY + ORDER_UPDATED_ASC;
    private static final String PAGE_ATT_UPDATED_ASC_AFTER =
            PAGE_SELECT + WHERE_ATT_ANY + SEEK_UPDATED_ASC + ORDER_UPDATED_ASC;

    private static final String COUNT_BASE = "SELECT COUNT(*) " + BASE_WHERE;
    private static final String COUNT_UNKNOWN = COUNT_BASE + ATT_UNKNOWN;
    private static final String COUNT_DONE_NOT_VERIFIED = COUNT_BASE + ATT_DONE_NOT_VERIFIED;
    private static final String COUNT_DONE_TESTS_WAIVED = COUNT_BASE + ATT_DONE_TESTS_WAIVED;
    private static final String COUNT_DONE_THEN_FAILED = COUNT_BASE + ATT_DONE_THEN_FAILED;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public TaskQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<TaskSummary> page(ProjectId project, Filter filter, MaxRows maxRows, @Nullable Position after) {
        return page(project, filter, maxRows, DateQuery.NONE, after);
    }

    public KeysetPage<TaskSummary> page(ProjectId project, Filter filter, MaxRows maxRows, DateQuery dates,
            @Nullable Position after) {
        return page(project, filter, maxRows, dates, after, null);
    }

    public KeysetPage<TaskSummary> page(ProjectId project, Filter filter, MaxRows maxRows, DateQuery dates,
            @Nullable Position after, @Nullable String milestoneId) {
        DateQuery order = dates.defaultOrder(DateQuery.Column.CREATED, false);
        String sql = pageSql(filter.attention(), order, after != null);
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows.value() + 1), project, filter, dates, milestoneId);
        if (after != null) {
            spec = order.bindSeek(spec, after.at(), after.id().value());
        }
        List<TaskSummary> fetched = spec.query((rs, _) -> new TaskSummary(TaskId.of(rs.getString("id")),
                rs.getString("title"), TaskState.valueOf(rs.getString("state")), rs.getString("owner_actor_id"),
                rs.getLong("version"), Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "updated_at")))).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    public long count(ProjectId project, Filter filter, DateQuery dates, @Nullable String milestoneId) {
        String sql = countSql(filter.attention());
        return bindMatching(jdbc.sql(sql), project, filter, dates, milestoneId)
                .query(Long.class).single();
    }

    private static String countSql(@Nullable AttentionKind attention) {
        if (attention == null) {
            return COUNT_BASE;
        }
        return switch (attention) {
            case TASK_UNKNOWN -> COUNT_UNKNOWN;
            case DONE_NOT_VERIFIED -> COUNT_DONE_NOT_VERIFIED;
            case DONE_TESTS_WAIVED -> COUNT_DONE_TESTS_WAIVED;
            case DONE_THEN_FAILED -> COUNT_DONE_THEN_FAILED;
            case OPEN_WITH_DELIVERABLE, RESOLVED_WITHOUT_DELIVERABLE, OPEN_NO_OWNER, RESOLVED_TESTS_WAIVED,
                    RESOLVED_THEN_FAILED, SPEC_COMPLETED_NOT_VERIFIED, CRITERION_NOT_MET,
                    CRITERION_COMPLETED_NOT_VERIFIED ->
                throw new IllegalArgumentException("not a task attention kind: " + attention);
        };
    }

    private static String pageSql(@Nullable AttentionKind attention, DateQuery order, boolean hasAfter) {
        boolean withAttention = attention != null;
        if (withAttention) {
            countSql(attention);
        }
        DateQuery.Column sort = Objects.requireNonNull(order.sort());
        boolean updated = switch (sort) {
            case CREATED -> false;
            case UPDATED -> true;
            case OCCURRED -> throw new IllegalArgumentException("unsupported task sort column: " + sort);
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
            default -> throw new IllegalStateException("unreachable task query mask");
        };
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        Instant createdFrom = dates.field() == DateQuery.Column.CREATED ? dates.from() : null;
        Instant createdUntil = dates.field() == DateQuery.Column.CREATED ? dates.until() : null;
        Instant updatedFrom = dates.field() == DateQuery.Column.UPDATED ? dates.from() : null;
        Instant updatedUntil = dates.field() == DateQuery.Column.UPDATED ? dates.until() : null;
        if ((dates.from() != null || dates.until() != null) && dates.field() == DateQuery.Column.OCCURRED) {
            throw new IllegalArgumentException("unsupported task date column: " + dates.field());
        }
        TaskState state = filter.state();
        AttentionKind attention = filter.attention();
        return StateParameters.bind(spec.param("project", project.value()))
                .param("state", state == null ? null : state.name(), Types.VARCHAR)
                .param("owner", filter.owner(), Types.VARCHAR)
                .param("milestoneId", milestoneId, Types.VARCHAR)
                .param("attention", attention == null ? null : attention.name(), Types.VARCHAR)
                .param("createdFrom", UtcTime.toDb(createdFrom), Types.TIMESTAMP)
                .param("createdUntil", UtcTime.toDb(createdUntil), Types.TIMESTAMP)
                .param("updatedFrom", UtcTime.toDb(updatedFrom), Types.TIMESTAMP)
                .param("updatedUntil", UtcTime.toDb(updatedUntil), Types.TIMESTAMP);
    }

}
