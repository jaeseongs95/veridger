// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TaskId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Issue lists and project-scoped keyword searches, in keyset pages ({@code created_at`/`id} comparisons).
 */
@Repository
public class IssueQueryRepository {

    /** Optional filters; {@code owner} matches the assigned owner, {@code text} a part of the title or id. */
    public record Filter(@Nullable List<IssueStatus> statuses, @Nullable List<CodeValue> severities,
            @Nullable List<CodeValue> categories, @Nullable Instant createdFrom, @Nullable Instant createdTo,
            @Nullable List<String> owners, @Nullable List<AttentionKind> attentions, @Nullable TaskId taskId,
            @Nullable String text) {
        public static final Filter NONE = new Filter(null, null, null, null, null, null, null, null);

        public Filter {
            statuses = FilterValues.sorted(statuses);
            severities = FilterValues.sorted(severities, Comparator.comparing(CodeValue::value));
            categories = FilterValues.sorted(categories, Comparator.comparing(CodeValue::value));
            owners = FilterValues.sorted(owners);
            attentions = FilterValues.sorted(attentions);
        }

        public Filter(@Nullable List<IssueStatus> statuses, @Nullable List<CodeValue> severities,
                @Nullable List<CodeValue> categories, @Nullable Instant createdFrom, @Nullable Instant createdTo,
                @Nullable List<String> owners, @Nullable List<AttentionKind> attentions, @Nullable TaskId taskId) {
            this(statuses, severities, categories, createdFrom, createdTo, owners, attentions, taskId, null);
        }

        public Filter(@Nullable List<IssueStatus> statuses, @Nullable List<CodeValue> severities,
                @Nullable List<CodeValue> categories, @Nullable Instant createdFrom, @Nullable Instant createdTo,
                @Nullable List<String> owners, @Nullable List<AttentionKind> attentions) {
            this(statuses, severities, categories, createdFrom, createdTo, owners, attentions, null);
        }

        /** The text of the key of a cursor. */
        @Override
        public String toString() {
            return "Filter[status=" + FilterValues.shown(statuses) + ", severity=" + FilterValues.shown(severities)
                    + ", category=" + FilterValues.shown(categories) + ", createdFrom=" + createdFrom + ", createdTo="
                    + createdTo + ", owner=" + FilterValues.shown(owners) + ", attention=" + FilterValues.shown(attentions)
                    + ", taskId=" + taskId + ", text=" + text + "]";
        }
    }

    /** Sort order for issue lists. */
    public enum Order {
        NEWEST_FIRST, OLDEST_FIRST
    }

    /** Position after the last row of a page. */
    public record Position(Instant at, IssueId id) {
    }

    private static final String PAGE_SELECT = "SELECT id, title, category, severity, status, merged_into, "
            + "owner_actor_id, version, created_at, updated_at ";
    private static final String BASE_WHERE = "FROM issue WHERE project_id = :project";
    /**
     * The items of the milestone. The test for null stays although the text is written only with a milestone: without it PostgreSQL
     * turns the list into a join and looks up each item of the milestone.
     */
    private static final String IN_MILESTONE = " AND (CAST(:milestoneId AS VARCHAR) IS NULL OR id IN (SELECT item_id "
            + "FROM milestone_item WHERE project_id = :project AND item_kind = " + StateParameters.token(HistoryEntity.ISSUE)
            + " AND milestone_id = :milestoneId))";

    private static final String PAGE_ROWS = PAGE_SELECT + BASE_WHERE;
    private static final String COUNT_BASE = "SELECT COUNT(*) " + BASE_WHERE;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public IssueQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<IssueSummary> page(ProjectId project, Filter filter, MaxRows maxRows, Order order,
            @Nullable Position after) {
        return page(project, filter, maxRows, order, DateQuery.NONE, after);
    }

    public KeysetPage<IssueSummary> page(ProjectId project, Filter filter, MaxRows maxRows, Order order,
            DateQuery dates, @Nullable Position after) {
        return page(project, filter, maxRows, order, dates, after, null);
    }

    public KeysetPage<IssueSummary> page(ProjectId project, Filter filter, MaxRows maxRows, Order order,
            DateQuery dates, @Nullable Position after, @Nullable String milestoneId) {
        DateQuery sort = dates.defaultOrder(DateQuery.Column.CREATED, order == Order.OLDEST_FIRST);
        ItemListPages.Seek seek = after == null ? null : new ItemListPages.Seek(after.at(), after.id().value());
        ItemListPages pages = ItemListPages.of("issue", sort);
        String sql = PAGE_ROWS + conditions(filter, dates, milestoneId) + (seek == null ? pages.first : pages.after);
        JdbcClient.StatementSpec page = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"));
        return readPage(bindMatching(ItemListPages.bind(page, sort, maxRows, seek), project, filter, dates, milestoneId), maxRows);
    }

    public long count(ProjectId project, Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return bindMatching(jdbc.sql(countSql(filter, dates, milestoneId)), project, filter, dates, milestoneId)
                .query(Long.class).single();
    }

    private static String countSql(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return COUNT_BASE + conditions(filter, dates, milestoneId);
    }

    /**
     * The conditions that are given, for the list and its count. One that is not given is not written: an optional condition
     * ({@code :x IS NULL OR ...}) makes PostgreSQL expect almost no rows in the plan it keeps for a repeated statement.
     */
    private static String conditions(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        return (milestoneId == null ? "" : IN_MILESTONE)
                + (filter.statuses().isEmpty() ? "" : " AND status IN (:statuses)")
                + (filter.severities().isEmpty() ? "" : " AND severity IN (:severities)")
                + (filter.categories().isEmpty() ? "" : " AND category IN (:categories)")
                + (filter.createdFrom() == null ? "" : " AND created_at >= :from")
                + (filter.createdTo() == null ? "" : " AND created_at <= :to")
                + (filter.owners().isEmpty() ? "" : " AND owner_actor_id IN (:owners)")
                + (filter.taskId() == null ? "" : " AND EXISTS (SELECT 1 FROM issue_task it WHERE it.task_id = :taskId "
                        + "AND it.issue_id = issue.id)")
                + (filter.text() == null ? "" : TitleOrId.CONDITION)
                + ItemListPages.range(dates.field(), dates.from() != null, dates.until() != null)
                + AttentionSql.anyOf(filter.attentions(), HistoryEntity.ISSUE);
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        TaskId taskId = filter.taskId();
        return TitleOrId.bind(dates.bindItemRange(spec, "issue"), filter.text()).param("project", project.value())
                .param("statuses", filter.statuses().stream().map(IssueStatus::name).toList())
                .param("severities", filter.severities().stream().map(CodeValue::value).toList())
                .param("categories", filter.categories().stream().map(CodeValue::value).toList())
                .param("from", UtcTime.toDb(filter.createdFrom()), Types.TIMESTAMP)
                .param("to", UtcTime.toDb(filter.createdTo()), Types.TIMESTAMP)
                .param("owners", filter.owners())
                .param("taskId", taskId == null ? null : taskId.value(), Types.VARCHAR)
                .param("milestoneId", milestoneId, Types.VARCHAR);
    }

    public KeysetPage<IssueSummary> search(ProjectId project, List<String> keywords, KeywordMatch match,
            MaxRows maxRows) {
        if (keywords.isEmpty()) {
            throw new IllegalArgumentException("keywords must not be empty");
        }
        List<String> terms = new ArrayList<>();
        for (int i = 0; i < keywords.size(); i++) {
            terms.add("(LOWER(title) LIKE LOWER(:k" + i + ") ESCAPE '\\' "
                    + "OR LOWER(symptom) LIKE LOWER(:k" + i + ") ESCAPE '\\' "
                    + "OR LOWER(root_cause) LIKE LOWER(:k" + i + ") ESCAPE '\\')");
        }
        String joined = String.join(match == KeywordMatch.ALL ? " AND " : " OR ", terms);
        String sql = PAGE_SELECT + "FROM issue WHERE project_id = :project AND (" + joined + ") ORDER BY created_at DESC, id DESC";
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("project", project.value()).param("row_count", maxRows.value() + 1);
        for (int i = 0; i < keywords.size(); i++) {
            spec = spec.param("k" + i, LikePattern.contains(keywords.get(i)));
        }
        return readPage(spec, maxRows);
    }

    private static KeysetPage<IssueSummary> readPage(JdbcClient.StatementSpec spec, MaxRows maxRows) {
        List<IssueSummary> fetched = spec.query((rs, _) -> {
            String merged = rs.getString("merged_into");
            return new IssueSummary(IssueId.of(rs.getString("id")), rs.getString("title"),
                    CodeValue.of(rs.getString("category")), CodeValue.of(rs.getString("severity")),
                    IssueStatus.valueOf(rs.getString("status")), merged == null ? null : IssueId.of(merged),
                    rs.getString("owner_actor_id"), rs.getLong("version"),
                    Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                    Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
        }).list();
        return KeysetPage.of(fetched, maxRows.value());
    }
}
