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
import org.veridger.domain.value.FilterValues;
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

    /**
     * Optional filters; {@code owner} is the exact owner id, {@code attention} a spec attention kind, {@code text} a part of
     * the title or id.
     */
    public record Filter(List<SpecStatus> statuses, @Nullable SpecId parentId,
            List<String> priorities, List<String> owners, List<AttentionKind> attentions,
            @Nullable String text) {
        public static final Filter NONE = Filter.of(List.of(), null, List.of(), List.of(), List.of());

        public Filter {
            statuses = FilterValues.sorted(statuses);
            priorities = FilterValues.sorted(priorities);
            owners = FilterValues.sorted(owners);
            attentions = FilterValues.sorted(attentions);
        }

        public static Filter of(List<SpecStatus> statuses, @Nullable SpecId parentId, List<String> priorities,
                List<String> owners, List<AttentionKind> attentions) {
            return new Filter(statuses, parentId, priorities, owners, attentions, null);
        }

        /** The text of the key of a cursor. */
        @Override
        public String toString() {
            return FilterValues.key("Filter", "status", FilterValues.shown(statuses), "parentId", parentId,
                    "priority", FilterValues.shown(priorities), "owner", FilterValues.shown(owners),
                    "attention", FilterValues.shown(attentions), "text", text);
        }
    }

    /** Position after the last row of a page. */
    public record Position(Instant at, SpecId id) {
    }

    private static final String PAGE_SELECT = "SELECT id, parent_id, title, status, priority, owner_actor_id, "
            + "version, created_at, updated_at ";
    private static final String BASE_WHERE = "FROM spec WHERE project_id = :project";
    /** The items of the milestone; the test for null stays for the reason that {@link TaskQueryRepository} gives. */
    private static final String IN_MILESTONE = " AND (CAST(:milestoneId AS VARCHAR) IS NULL OR id IN (SELECT item_id "
            + "FROM milestone_item WHERE project_id = :project AND item_kind = " + StateParameters.token(HistoryEntity.SPEC)
            + " AND milestone_id = :milestoneId))";
    private static final String PAGE_ROWS = PAGE_SELECT + BASE_WHERE;
    private static final String COUNT_BASE = "SELECT COUNT(*) " + BASE_WHERE;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public SpecQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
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
        ItemListPages.Seek seek = after == null ? null : new ItemListPages.Seek(after.at(), after.id().value());
        ItemListPages pages = ItemListPages.of("spec", order);
        String sql = PAGE_ROWS + conditions(filter, dates, milestoneId) + (seek == null ? pages.first : pages.after);
        JdbcClient.StatementSpec page = ItemListPages.bind(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")), order, maxRows, seek);
        List<SpecSummary> fetched = bindMatching(page, project, filter, dates, milestoneId).query((rs, _) -> {
            String rawParent = rs.getString("parent_id");
            return new SpecSummary(SpecId.of(rs.getString("id")), rawParent == null ? null : SpecId.of(rawParent),
                    rs.getString("title"), SpecStatus.valueOf(rs.getString("status")), rs.getString("priority"),
                    rs.getString("owner_actor_id"), rs.getLong("version"),
                    Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                    Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
        }).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    /** The priorities that the specifications of the project have, for a filter to choose from; a priority is free text. */
    public List<String> priorities(ProjectId project) {
        return jdbc.sql("SELECT DISTINCT priority FROM spec WHERE project_id = :project AND priority IS NOT NULL "
                        + "ORDER BY priority")
                .param("project", project.value())
                .query((rs, _) -> Objects.requireNonNull(rs.getString("priority"), "priority")).list();
    }

    public long count(ProjectId project, Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return bindMatching(jdbc.sql(countSql(filter, dates, milestoneId)), project, filter, dates, milestoneId)
                .query(Long.class).single();
    }

    private static String countSql(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return COUNT_BASE + conditions(filter, dates, milestoneId);
    }

    /** The conditions that are given, for the list and its count; one that is not given is not written, as in the list of the tasks. */
    private static String conditions(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return (milestoneId == null ? "" : IN_MILESTONE)
                + (filter.statuses().isEmpty() ? "" : " AND status IN (:statuses)")
                + (filter.parentId() == null ? "" : " AND parent_id = :parentId")
                + (filter.priorities().isEmpty() ? "" : " AND priority IN (:priorities)")
                + (filter.owners().isEmpty() ? "" : " AND owner_actor_id IN (:owners)")
                + (filter.text() == null ? "" : TitleOrId.CONDITION)
                + ItemListPages.range(dates.field(), dates.from() != null, dates.until() != null)
                // refuses a kind of another record, as a programming error
                + AttentionSql.anyOf(filter.attentions(), HistoryEntity.SPEC);
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec stmt, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        SpecId parentId = filter.parentId();
        return TitleOrId.bind(dates.bindItemRange(stmt, "spec"), filter.text()).param("project", project.value())
                .param("statuses", filter.statuses().stream().map(SpecStatus::name).toList())
                .param("parentId", parentId == null ? null : parentId.value(), Types.VARCHAR)
                .param("priorities", filter.priorities())
                .param("owners", filter.owners())
                .param("milestoneId", milestoneId, Types.VARCHAR);
    }
}
