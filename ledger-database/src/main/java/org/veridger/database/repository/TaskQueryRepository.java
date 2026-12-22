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
            + "WHERE project_id = :project AND item_kind = " + StateParameters.token(HistoryEntity.TASK)
            + " AND milestone_id = :milestoneId)) "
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

    private static final String PAGE_ROWS = PAGE_SELECT + BASE_WHERE;
    private static final String ATTENTION_PAGE_ROWS = PAGE_SELECT + WHERE_ATT_ANY;

    private static final String COUNT_BASE = "SELECT COUNT(*) " + BASE_WHERE;
    private static final String COUNT_UNKNOWN = COUNT_BASE + ATT_UNKNOWN;
    private static final String COUNT_DONE_NOT_VERIFIED = COUNT_BASE + ATT_DONE_NOT_VERIFIED;
    private static final String COUNT_DONE_TESTS_WAIVED = COUNT_BASE + ATT_DONE_TESTS_WAIVED;
    private static final String COUNT_DONE_THEN_FAILED = COUNT_BASE + ATT_DONE_THEN_FAILED;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public TaskQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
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
        ItemListPages.Seek seek = after == null ? null : new ItemListPages.Seek(after.at(), after.id().value());
        ItemListPages pages = ItemListPages.of("task", order);
        String sql = pageRows(filter.attention()) + (seek == null ? pages.first : pages.after);
        JdbcClient.StatementSpec page = ItemListPages.bind(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")), order, maxRows, seek);
        List<TaskSummary> fetched = bindMatching(page, project, filter, dates, milestoneId).query((rs, _) -> new TaskSummary(
                TaskId.of(rs.getString("id")),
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

    private static String pageRows(@Nullable AttentionKind attention) {
        if (attention == null) {
            return PAGE_ROWS;
        }
        if (attention.entity() != HistoryEntity.TASK) {
            throw new IllegalArgumentException("not a task attention kind: " + attention);
        }
        return ATTENTION_PAGE_ROWS;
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

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        TaskState state = filter.state();
        AttentionKind attention = filter.attention();
        return dates.bindItemRange(spec, "task").param("project", project.value())
                .param("state", state == null ? null : state.name(), Types.VARCHAR)
                .param("owner", filter.owner(), Types.VARCHAR)
                .param("milestoneId", milestoneId, Types.VARCHAR)
                .param("attention", attention == null ? null : attention.name(), Types.VARCHAR);
    }
}
