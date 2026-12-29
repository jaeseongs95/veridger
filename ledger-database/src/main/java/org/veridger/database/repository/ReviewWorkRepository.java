// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;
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

    /** The condition that narrows one kind of work to a project; the statement of every project has none. */
    private static final String IN_PROJECT = " AND w.project_id = :project";

    private static final String WAITING = union(kind -> waiting(kind, ""));
    private static final String WAITING_IN_PROJECT = union(kind -> waiting(kind, IN_PROJECT));
    private static final String RETURNED = union(kind -> returned(kind, ""));
    private static final String RETURNED_IN_PROJECT = union(kind -> returned(kind, IN_PROJECT));

    private static final String COUNT_WAITING = "SELECT COUNT(*) FROM (" + WAITING + ") i";
    private static final String COUNT_WAITING_IN_PROJECT = "SELECT COUNT(*) FROM (" + WAITING_IN_PROJECT + ") i";
    private static final String COUNT_RETURNED = "SELECT COUNT(*) FROM (" + RETURNED + ") i";
    private static final String COUNT_RETURNED_IN_PROJECT = "SELECT COUNT(*) FROM (" + RETURNED_IN_PROJECT + ") i";

    private static final String AFTER = ") i WHERE i.history_id > :after ORDER BY i.history_id";
    private static final String PAGE_WAITING = "SELECT i.* FROM (" + WAITING + AFTER;
    private static final String PAGE_WAITING_IN_PROJECT = "SELECT i.* FROM (" + WAITING_IN_PROJECT + AFTER;
    private static final String PAGE_RETURNED = "SELECT i.* FROM (" + RETURNED + AFTER;
    private static final String PAGE_RETURNED_IN_PROJECT = "SELECT i.* FROM (" + RETURNED_IN_PROJECT + AFTER;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public ReviewWorkRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    /** The newest row that reported the item as finished is what it waits with. */
    private static String waiting(Kind kind, String narrowing) {
        return select(kind) + " JOIN history h ON h.id = (SELECT MAX(x.id) FROM history x WHERE x.entity = "
                + StateParameters.of(kind.entity()) + " AND x.entity_id = w.id AND x.to_state = " + StateParameters.of(kind.reported())
                + ") WHERE w." + kind.state() + " = " + StateParameters.of(kind.reported()) + narrowing;
    }

    /**
     * The newest row that reported the item as finished, or took it out of the reported or the verified state, is the return of a
     * reviewer. A return that was undone or answered with a new report is followed by such a report, so it is not the newest one.
     */
    private static String returned(Kind kind, String narrowing) {
        return select(kind) + " JOIN history h ON h.id = (SELECT MAX(x.id) FROM history x WHERE x.entity = "
                + StateParameters.of(kind.entity()) + " AND x.entity_id = w.id AND (x.to_state = " + StateParameters.of(kind.reported())
                + " OR x.from_state IN (" + StateParameters.of(kind.reported(), kind.verified()) + "))) WHERE w." + kind.state()
                + " IN (" + StateParameters.of(kind.unfinished().toArray(Enum<?>[]::new)) + ") AND h.from_state IN ("
                + StateParameters.of(kind.reported(), kind.verified()) + ") AND h.to_state = " + StateParameters.of(kind.working())
                + " AND h.login = :reviewer" + narrowing;
    }

    private static String select(Kind kind) {
        return "SELECT h.id AS history_id, h.entity, w.id, w.project_id, w.title, w." + kind.state()
                + " AS state, h.author_id, h.occurred_at, h.reason FROM " + kind.table() + " w";
    }

    private static String union(Function<Kind, String> statement) {
        return KINDS.stream().map(statement).collect(Collectors.joining(" UNION ALL "));
    }

    /** How many items there are of {@code work}, in one project or in all. */
    public long count(ReviewWork work, @Nullable String project) {
        boolean every = project == null || project.isEmpty();
        String statement = switch (work) {
            case WAITING -> every ? COUNT_WAITING : COUNT_WAITING_IN_PROJECT;
            case RETURNED -> every ? COUNT_RETURNED : COUNT_RETURNED_IN_PROJECT;
        };
        return bound(jdbc.sql(statement), project).query(Long.class).single();
    }

    /** The items after {@code afterHistory}, the one that waits longest first. */
    public KeysetPage<Item> page(ReviewWork work, @Nullable String project, long afterHistory, int maxRows) {
        boolean every = project == null || project.isEmpty();
        String statement = switch (work) {
            case WAITING -> every ? PAGE_WAITING : PAGE_WAITING_IN_PROJECT;
            case RETURNED -> every ? PAGE_RETURNED : PAGE_RETURNED_IN_PROJECT;
        };
        return KeysetPage.of(bound(jdbc.sql(sqlBuilder.applyLimit(statement, ":row_count")), project)
                .param("after", afterHistory).param("row_count", maxRows + 1)
                .query((rs, _) -> item(rs)).list(), maxRows);
    }

    /** The narrowing of a search: a kind of record (none: every kind) and a part of its title or ID (none: every one). */
    public record Search(@Nullable HistoryEntity entity, @Nullable String text) {
    }

    /** As {@link #page}, only the items that {@code search} finds. */
    public KeysetPage<Item> find(ReviewWork work, @Nullable String project, Search search, long afterHistory, int maxRows) {
        String statement = "SELECT i.* FROM (" + found(work, project, search) + AFTER;
        return KeysetPage.of(searching(jdbc.sql(sqlBuilder.applyLimit(statement, ":row_count")), project, search)
                .param("after", afterHistory).param("row_count", maxRows + 1)
                .query((rs, _) -> item(rs)).list(), maxRows);
    }

    /** How many items {@link #find} finds. */
    public long countFound(ReviewWork work, @Nullable String project, Search search) {
        return searching(jdbc.sql("SELECT COUNT(*) FROM (" + found(work, project, search) + ") i"), project, search)
                .query(Long.class).single();
    }

    private static String found(ReviewWork work, @Nullable String project, Search search) {
        String narrowing = (project == null || project.isEmpty() ? "" : IN_PROJECT) + (search.text() == null ? ""
                : " AND (LOWER(w.title) LIKE LOWER(:text) ESCAPE '\\' OR LOWER(w.id) LIKE LOWER(:text) ESCAPE '\\')");
        return KINDS.stream().filter(kind -> search.entity() == null || search.entity() == kind.entity())
                .map(kind -> work == ReviewWork.WAITING ? waiting(kind, narrowing) : returned(kind, narrowing))
                .collect(Collectors.joining(" UNION ALL "));
    }

    private static JdbcClient.StatementSpec searching(JdbcClient.StatementSpec statement, @Nullable String project,
            Search search) {
        String text = search.text();
        JdbcClient.StatementSpec bound = bound(statement, project);
        return text == null ? bound : bound.param("text", LikePattern.contains(text));
    }

    private static Item item(ResultSet rs) throws SQLException {
        return new Item(rs.getLong("history_id"), HistoryEntity.valueOf(rs.getString("entity")).token(), rs.getString("id"),
                rs.getString("project_id"), rs.getString("title"), rs.getString("state"), rs.getString("author_id"),
                UtcTime.readPresent(rs, "occurred_at"), rs.getString("reason"));
    }

    private static JdbcClient.StatementSpec bound(JdbcClient.StatementSpec statement, @Nullable String project) {
        return statement.param("project", project == null ? "" : project).param("reviewer", Channel.REVIEWER.login());
    }
}
