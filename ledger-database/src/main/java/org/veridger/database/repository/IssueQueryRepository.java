// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.CodeValue;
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

    /** Optional filters; {@code owner} matches explicit owner or the latest deliverable recorder. */
    public record Filter(@Nullable IssueStatus status, @Nullable CodeValue severity, @Nullable CodeValue category,
            @Nullable Instant createdFrom, @Nullable Instant createdTo, @Nullable String owner,
            @Nullable AttentionKind attention, @Nullable TaskId taskId) {
        public static final Filter NONE = new Filter(null, null, null, null, null, null, null, null);

        public Filter(@Nullable IssueStatus status, @Nullable CodeValue severity, @Nullable CodeValue category,
                @Nullable Instant createdFrom, @Nullable Instant createdTo, @Nullable String owner,
                @Nullable AttentionKind attention) {
            this(status, severity, category, createdFrom, createdTo, owner, attention, null);
        }
    }

    /** Sort order for issue lists. */
    public enum Order {
        NEWEST_FIRST, OLDEST_FIRST
    }

    /** Position after the last row of a page. */
    public record Position(Instant at, IssueId id) {
    }

    private static final String LATEST_DELIVERABLE_OWNER = "(SELECT d.recorded_by FROM deliverable d WHERE d.id = "
            + "(SELECT MAX(d2.id) FROM deliverable d2 WHERE d2.target_entity = 'ISSUE' AND d2.target_id = issue.id))";

    private static final String EFFECTIVE_OWNER = "COALESCE(owner_actor_id, " + LATEST_DELIVERABLE_OWNER + ")";

    private static final String OWNER_EQUALS = "(owner_actor_id = :owner OR (owner_actor_id IS NULL "
            + "AND EXISTS (SELECT 1 FROM deliverable d3 WHERE d3.target_entity = 'ISSUE' "
            + "AND d3.recorded_by = :owner AND d3.target_id = issue.id) "
            + "AND " + LATEST_DELIVERABLE_OWNER + " = :owner))";

    private static final String PAGE_SELECT = "SELECT id, title, category, severity, status, merged_into, "
            + EFFECTIVE_OWNER + " AS effective_owner, version, created_at, updated_at ";
    private static final String BASE_WHERE = "FROM issue WHERE project_id = :project "
            + "AND (CAST(:status AS VARCHAR) IS NULL OR status = :status) "
            + "AND (CAST(:severity AS VARCHAR) IS NULL OR severity = :severity) "
            + "AND (CAST(:category AS VARCHAR) IS NULL OR category = :category) "
            + "AND (CAST(:from AS TIMESTAMP) IS NULL OR created_at >= :from) "
            + "AND (CAST(:to AS TIMESTAMP) IS NULL OR created_at <= :to) "
            + "AND (CAST(:owner AS VARCHAR) IS NULL OR " + OWNER_EQUALS + ") "
            + "AND (CAST(:taskId AS VARCHAR) IS NULL OR EXISTS (SELECT 1 FROM issue_task it "
            + "WHERE it.task_id = :taskId AND it.issue_id = issue.id)) "
            + "AND (CAST(:milestoneId AS VARCHAR) IS NULL OR id IN (SELECT item_id FROM milestone_item "
            + "WHERE project_id = :project AND item_kind = 'issue' AND milestone_id = :milestoneId)) "
            + "AND (CAST(:createdFrom AS TIMESTAMP) IS NULL OR created_at >= :createdFrom) "
            + "AND (CAST(:createdUntil AS TIMESTAMP) IS NULL OR created_at < :createdUntil) "
            + "AND (CAST(:updatedFrom AS TIMESTAMP) IS NULL OR updated_at >= :updatedFrom) "
            + "AND (CAST(:updatedUntil AS TIMESTAMP) IS NULL OR updated_at < :updatedUntil)";
    private static final String ATT_OPEN_WITH_DELIVERABLE =
            " AND " + AttentionSql.condition(AttentionKind.OPEN_WITH_DELIVERABLE, HistoryEntity.ISSUE);
    private static final String ATT_RESOLVED_WITHOUT_DELIVERABLE =
            " AND " + AttentionSql.condition(AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, HistoryEntity.ISSUE);
    private static final String ATT_OPEN_NO_OWNER =
            " AND " + AttentionSql.condition(AttentionKind.OPEN_NO_OWNER, HistoryEntity.ISSUE);
    private static final String ATT_RESOLVED_TESTS_WAIVED =
            " AND " + AttentionSql.condition(AttentionKind.RESOLVED_TESTS_WAIVED, HistoryEntity.ISSUE);
    private static final String ATT_RESOLVED_THEN_FAILED =
            " AND " + AttentionSql.condition(AttentionKind.RESOLVED_THEN_FAILED, HistoryEntity.ISSUE);
    private static final String WHERE_ATT_ANY = BASE_WHERE + " AND ("
            + "(CAST(:attention AS VARCHAR) = 'OPEN_WITH_DELIVERABLE' AND "
            + AttentionSql.condition(AttentionKind.OPEN_WITH_DELIVERABLE, HistoryEntity.ISSUE) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'RESOLVED_WITHOUT_DELIVERABLE' AND "
            + AttentionSql.condition(AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, HistoryEntity.ISSUE) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'OPEN_NO_OWNER' AND "
            + AttentionSql.condition(AttentionKind.OPEN_NO_OWNER, HistoryEntity.ISSUE) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'RESOLVED_TESTS_WAIVED' AND "
            + AttentionSql.condition(AttentionKind.RESOLVED_TESTS_WAIVED, HistoryEntity.ISSUE) + ") "
            + "OR (CAST(:attention AS VARCHAR) = 'RESOLVED_THEN_FAILED' AND "
            + AttentionSql.condition(AttentionKind.RESOLVED_THEN_FAILED, HistoryEntity.ISSUE) + "))";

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
    private static final String COUNT_OPEN_WITH_DELIVERABLE = COUNT_BASE + ATT_OPEN_WITH_DELIVERABLE;
    private static final String COUNT_RESOLVED_WITHOUT_DELIVERABLE = COUNT_BASE + ATT_RESOLVED_WITHOUT_DELIVERABLE;
    private static final String COUNT_OPEN_NO_OWNER = COUNT_BASE + ATT_OPEN_NO_OWNER;
    private static final String COUNT_RESOLVED_TESTS_WAIVED = COUNT_BASE + ATT_RESOLVED_TESTS_WAIVED;
    private static final String COUNT_RESOLVED_THEN_FAILED = COUNT_BASE + ATT_RESOLVED_THEN_FAILED;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public IssueQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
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
        String sql = pageSql(filter.attention(), sort, after != null);
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows.value() + 1), project, filter, dates, milestoneId);
        if (after != null) {
            spec = sort.bindSeek(spec, after.at(), after.id().value());
        }
        return readPage(spec, maxRows);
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
            case OPEN_WITH_DELIVERABLE -> COUNT_OPEN_WITH_DELIVERABLE;
            case RESOLVED_WITHOUT_DELIVERABLE -> COUNT_RESOLVED_WITHOUT_DELIVERABLE;
            case OPEN_NO_OWNER -> COUNT_OPEN_NO_OWNER;
            case RESOLVED_TESTS_WAIVED -> COUNT_RESOLVED_TESTS_WAIVED;
            case RESOLVED_THEN_FAILED -> COUNT_RESOLVED_THEN_FAILED;
            case SPEC_COMPLETED_NOT_VERIFIED, TASK_UNKNOWN, DONE_NOT_VERIFIED, DONE_TESTS_WAIVED,
                    DONE_THEN_FAILED, CRITERION_NOT_MET, CRITERION_COMPLETED_NOT_VERIFIED ->
                throw new IllegalArgumentException("not an issue attention kind: " + attention);
        };
    }

    private static String pageSql(@Nullable AttentionKind attention, DateQuery sort, boolean hasAfter) {
        boolean withAttention = attention != null;
        if (withAttention) {
            countSql(attention);
        }
        DateQuery.Column column = Objects.requireNonNull(sort.sort(), "sort");
        boolean updated = switch (column) {
            case CREATED -> false;
            case UPDATED -> true;
            case OCCURRED -> throw new IllegalArgumentException("unsupported issue sort column: " + column);
        };
        int key = (withAttention ? 8 : 0) | (updated ? 4 : 0) | (sort.ascending() ? 2 : 0) | (hasAfter ? 1 : 0);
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
            default -> throw new IllegalStateException("unreachable issue query mask");
        };
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, ProjectId project,
            Filter filter, DateQuery dates, @Nullable String milestoneId) {
        Instant createdFrom = dates.field() == DateQuery.Column.CREATED ? dates.from() : null;
        Instant createdUntil = dates.field() == DateQuery.Column.CREATED ? dates.until() : null;
        Instant updatedFrom = dates.field() == DateQuery.Column.UPDATED ? dates.from() : null;
        Instant updatedUntil = dates.field() == DateQuery.Column.UPDATED ? dates.until() : null;
        if ((dates.from() != null || dates.until() != null) && dates.field() == DateQuery.Column.OCCURRED) {
            throw new IllegalArgumentException("unsupported issue date column: " + dates.field());
        }
        IssueStatus status = filter.status();
        CodeValue severity = filter.severity();
        CodeValue category = filter.category();
        TaskId taskId = filter.taskId();
        AttentionKind attention = filter.attention();
        return StateParameters.bind(spec.param("project", project.value()))
                .param("status", status == null ? null : status.name(), Types.VARCHAR)
                .param("severity", severity == null ? null : severity.value(), Types.VARCHAR)
                .param("category", category == null ? null : category.value(), Types.VARCHAR)
                .param("from", UtcTime.toDb(filter.createdFrom()), Types.TIMESTAMP)
                .param("to", UtcTime.toDb(filter.createdTo()), Types.TIMESTAMP)
                .param("owner", filter.owner(), Types.VARCHAR)
                .param("taskId", taskId == null ? null : taskId.value(), Types.VARCHAR)
                .param("milestoneId", milestoneId, Types.VARCHAR)
                .param("attention", attention == null ? null : attention.name(), Types.VARCHAR)
                .param("createdFrom", UtcTime.toDb(createdFrom), Types.TIMESTAMP)
                .param("createdUntil", UtcTime.toDb(createdUntil), Types.TIMESTAMP)
                .param("updatedFrom", UtcTime.toDb(updatedFrom), Types.TIMESTAMP)
                .param("updatedUntil", UtcTime.toDb(updatedUntil), Types.TIMESTAMP);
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
        String sql = "SELECT id, title, category, severity, status, merged_into, " + EFFECTIVE_OWNER
                + " AS effective_owner, version, created_at, updated_at FROM issue WHERE project_id = :project AND ("
                + joined + ") ORDER BY created_at DESC, id DESC";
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
                    rs.getString("effective_owner"), rs.getLong("version"),
                    Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                    Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
        }).list();
        return KeysetPage.of(fetched, maxRows.value());
    }
}
