// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TaskId;

/**
 * Task lists, newest first, in keyset pages ({@code created_at < ? OR (created_at = ? AND id < ?)}); the limit is
 * {@code max + 1} rows in the row-limit clause of the actual product ({@link SqlBuilder}). Values are bind parameters,
 * the SQL is built from fixed fragments.
 */
@Repository
public class TaskQueryRepository {

    /**
     * Optional filters; {@code owner} is the exact owner id, {@code attention} one of the two task kinds, {@code text} a part
     * of the title or id.
     */
    public record Filter(List<TaskState> states, List<String> owners,
            List<AttentionKind> attentions, @Nullable String text) {
        public static final Filter NONE = Filter.of(List.of(), List.of(), List.of());

        public Filter {
            states = FilterValues.sorted(states);
            owners = FilterValues.sorted(owners);
            attentions = FilterValues.sorted(attentions);
        }

        public static Filter of(List<TaskState> states, List<String> owners,
                List<AttentionKind> attentions) {
            return new Filter(states, owners, attentions, null);
        }

        /** The text of the key of a cursor. */
        @Override
        public String toString() {
            return FilterValues.key("Filter", "state", FilterValues.shown(states), "owner", FilterValues.shown(owners),
                    "attention", FilterValues.shown(attentions), "text", text);
        }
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
    private static final String BASE_WHERE = "FROM task WHERE project_id = :project";
    /**
     * The items of the milestone. The test for null stays although the text is written only with a milestone: without it PostgreSQL
     * turns the list into a join and looks up each item of the milestone.
     */
    private static final String IN_MILESTONE = " AND (CAST(:milestoneId AS VARCHAR) IS NULL OR id IN (SELECT item_id "
            + "FROM milestone_item WHERE project_id = :project AND item_kind = " + StateParameters.token(HistoryEntity.TASK)
            + " AND milestone_id = :milestoneId))";

    private static final String PAGE_ROWS = PAGE_SELECT + BASE_WHERE;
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
        String sql = PAGE_ROWS + conditions(filter, dates, milestoneId)
                + AttentionSql.anyOf(filter.attentions(), HistoryEntity.TASK)
                + (seek == null ? pages.first : pages.after);
        JdbcClient.StatementSpec page = ItemListPages.bind(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")), order, maxRows, seek);
        List<TaskSummary> fetched = bindMatching(page, project, filter, dates, milestoneId).query((rs, _) -> new TaskSummary(
                TaskId.of(rs.getString("id")),
                rs.getString("title"), TaskState.valueOf(rs.getString("state")), rs.getString("owner_actor_id"),
                rs.getLong("version"), Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "updated_at")))).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    public long count(ProjectId project, Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return bindMatching(jdbc.sql(countSql(filter, dates, milestoneId)), project, filter, dates, milestoneId)
                .query(Long.class).single();
    }

    private static String countSql(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return AttentionSql.count(BASE_WHERE + conditions(filter, dates, milestoneId), filter.attentions(), HistoryEntity.TASK);
    }

    /**
     * The conditions that are given, for the list and its count, but for the attention kinds, which each adds its own way. One
     * that is not given is not written: an optional condition ({@code :x IS NULL OR ...}) makes PostgreSQL expect almost no
     * rows in the plan it keeps for a repeated statement.
     */
    private static String conditions(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return (milestoneId == null ? "" : IN_MILESTONE)
                + (filter.states().isEmpty() ? "" : " AND state IN (:states)")
                + (filter.owners().isEmpty() ? "" : " AND owner_actor_id IN (:owners)")
                + (filter.text() == null ? "" : TitleOrId.CONDITION)
                + ItemListPages.range(dates.field(), dates.from() != null, dates.until() != null);
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return TitleOrId.bind(dates.bindItemRange(spec, "task"), filter.text()).param("project", project.value())
                .param("states", filter.states().stream().map(TaskState::name).toList())
                .param("owners", filter.owners())
                .param("milestoneId", milestoneId, Types.VARCHAR);
    }
}
