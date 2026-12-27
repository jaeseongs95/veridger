// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.ReviewWork;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;

/**
 * The issues, specifications and tasks that wait for a reviewer or that a reviewer returned. Each is told with the history row that
 * put it there: the report of the finished work, or the return.
 */
@Repository
public class ReviewWorkRepository {

    /** One item: who reported or returned it, when, and why. */
    public record Item(long historyId, String entity, String id, String projectId, String title, String state, String author,
            Instant at, String reason) {
    }

    /** One kind of work: its table, the column of its state, and its states. */
    private record Kind(HistoryEntity entity, String table, String state, Enum<?> reported, Enum<?> verified, Enum<?> working,
            List<Enum<?>> unfinished) {
    }

    private static final List<Kind> KINDS = List.of(
            new Kind(HistoryEntity.ISSUE, "issue", "status", IssueStatus.RESOLVED, IssueStatus.VERIFIED,
                    IssueStatus.OPEN, List.of(IssueStatus.OPEN)),
            new Kind(HistoryEntity.SPEC, "spec", "status", SpecStatus.COMPLETED, SpecStatus.VERIFIED,
                    SpecStatus.ACTIVE, List.of(SpecStatus.PLANNED, SpecStatus.ACTIVE, SpecStatus.BLOCKED)),
            new Kind(HistoryEntity.TASK, "task", "state", TaskState.COMPLETED, TaskState.VERIFIED,
                    TaskState.ACTIVE, List.of(TaskState.PLANNED, TaskState.ACTIVE, TaskState.BLOCKED)));

    private static final Map<ReviewWork, String> ITEMS = new EnumMap<>(Map.of(
            ReviewWork.WAITING, KINDS.stream().map(ReviewWorkRepository::waiting).collect(Collectors.joining(" UNION ALL ")),
            ReviewWork.RETURNED, KINDS.stream().map(ReviewWorkRepository::returned).collect(Collectors.joining(" UNION ALL "))));

    /** The statement that counts the items of each kind of work. */
    private static final Map<ReviewWork, String> COUNTS = ITEMS.entrySet().stream().collect(Collectors.toUnmodifiableMap(
            Map.Entry::getKey, items -> "SELECT COUNT(*) FROM (" + items.getValue() + ") i"));

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public ReviewWorkRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    /** The newest row that reported the item as finished is what it waits with. */
    private static String waiting(Kind kind) {
        return select(kind) + " JOIN history h ON h.id = (SELECT MAX(x.id) FROM history x WHERE x.entity = "
                + StateParameters.of(kind.entity()) + " AND x.entity_id = w.id AND x.to_state = " + StateParameters.of(kind.reported())
                + ") WHERE w." + kind.state() + " = " + StateParameters.of(kind.reported()) + inProject();
    }

    /**
     * The newest row that reported the item as finished, or took it out of the reported or the verified state, is the return of a
     * reviewer. A return that was undone or answered with a new report is followed by such a report, so it is not the newest one.
     */
    private static String returned(Kind kind) {
        return select(kind) + " JOIN history h ON h.id = (SELECT MAX(x.id) FROM history x WHERE x.entity = "
                + StateParameters.of(kind.entity()) + " AND x.entity_id = w.id AND (x.to_state = " + StateParameters.of(kind.reported())
                + " OR x.from_state IN (" + StateParameters.of(kind.reported(), kind.verified()) + "))) WHERE w." + kind.state()
                + " IN (" + StateParameters.of(kind.unfinished().toArray(Enum<?>[]::new)) + ") AND h.from_state IN ("
                + StateParameters.of(kind.reported(), kind.verified()) + ") AND h.to_state = " + StateParameters.of(kind.working())
                + " AND h.login = :reviewer" + inProject();
    }

    private static String select(Kind kind) {
        return "SELECT h.id AS history_id, h.entity, w.id, w.project_id, w.title, w." + kind.state()
                + " AS state, h.author_id, h.occurred_at, h.reason FROM " + kind.table() + " w";
    }

    private static String inProject() {
        return " AND (:project = '' OR w.project_id = :project)";
    }

    /** How many items there are of {@code work}, in one project or in all. */
    public long count(ReviewWork work, @Nullable String project) {
        return bound(jdbc.sql(COUNTS.get(work)), project).query(Long.class).single();
    }

    /** The items after {@code afterHistory}, the one that waits longest first. */
    public KeysetPage<Item> page(ReviewWork work, @Nullable String project, long afterHistory, int maxRows) {
        return KeysetPage.of(bound(jdbc.sql(sqlBuilder.applyLimit("SELECT i.* FROM (" + ITEMS.get(work)
                + ") i WHERE i.history_id > :after ORDER BY i.history_id", ":row_count")), project)
                .param("after", afterHistory).param("row_count", maxRows + 1)
                .query((rs, _) -> new Item(rs.getLong("history_id"), HistoryEntity.valueOf(rs.getString("entity")).token(),
                        rs.getString("id"), rs.getString("project_id"), rs.getString("title"), rs.getString("state"),
                        rs.getString("author_id"), UtcTime.readPresent(rs, "occurred_at"), rs.getString("reason"))).list(), maxRows);
    }

    private static JdbcClient.StatementSpec bound(JdbcClient.StatementSpec statement, @Nullable String project) {
        return statement.param("project", project == null ? "" : project).param("reviewer", Channel.REVIEWER.login());
    }
}
