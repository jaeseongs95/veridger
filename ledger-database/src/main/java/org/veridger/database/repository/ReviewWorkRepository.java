// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.ReviewWork;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.FilterValues;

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
    private record Kind(DeliverableTarget entity, String table, String state, Enum<?> reported, Enum<?> verified, Enum<?> working,
            List<Enum<?>> unfinished) {
    }

    private static final List<Kind> KINDS = List.of(
            new Kind(DeliverableTarget.ISSUE, "issue", "status", IssueStatus.RESOLVED, IssueStatus.VERIFIED,
                    IssueStatus.OPEN, List.of(IssueStatus.OPEN, IssueStatus.ACTIVE)),
            new Kind(DeliverableTarget.SPEC, "spec", "status", SpecStatus.COMPLETED, SpecStatus.VERIFIED,
                    SpecStatus.ACTIVE, List.of(SpecStatus.PLANNED, SpecStatus.ACTIVE, SpecStatus.BLOCKED)),
            new Kind(DeliverableTarget.TASK, "task", "state", TaskState.COMPLETED, TaskState.VERIFIED,
                    TaskState.ACTIVE, List.of(TaskState.PLANNED, TaskState.ACTIVE, TaskState.BLOCKED)));

    /** The condition that narrows one kind of work to a project; the statement of every project has none. */
    private static final String IN_PROJECT = " AND w.project_id = :project";

    /** A part of the title or ID, which only the statement of a search that asks for one has. */
    private static final String WITH_TEXT =
            " AND (LOWER(w.title) LIKE LOWER(:text) ESCAPE '\\' OR LOWER(w.id) LIKE LOWER(:text) ESCAPE '\\')";

    /**
     * What one statement reads: the kind of work, the kinds of record (none: every kind), and whether it is narrowed to a
     * project and by a text. Each case has a fixed statement of its own, so a search of some kinds reads the tables of those
     * kinds only and no condition is switched off by a parameter.
     */
    private record Shape(ReviewWork work, Set<DeliverableTarget> entities, boolean inProject, boolean searched) {
    }

    /** The count and the page statement of one shape. */
    private record Statements(String count, String page) {
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;
    private final Map<Shape, Statements> statements;

    public ReviewWorkRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
        this.statements = statements();
    }

    /**
     * The newest row that reported the item as finished is what it waits with. It is looked up for one item at a time, so the
     * history of the other records is not read.
     */
    private String waiting(Kind kind, String narrowing) {
        String report = "SELECT x.id, x.entity, x.author_id, x.occurred_at, x.reason FROM history x WHERE x.entity = "
                + StateParameters.of(kind.entity()) + " AND x.entity_id = w.id AND x.to_state = "
                + StateParameters.of(kind.reported()) + " ORDER BY x.id DESC";
        return sqlBuilder.wrapLateralLimit(select(kind) + " CROSS JOIN LATERAL (", report, "1",
                ") h WHERE w." + kind.state() + " = " + StateParameters.of(kind.reported()) + narrowing);
    }

    /**
     * The newest row that reported the item as finished, or took it out of the reported or the verified state, is the return of a
     * reviewer. A return that was undone or answered with a new report is followed by such a report, so it is not the newest one.
     * The row is found as the return that no such row follows: the rows of the history are then read by one join, not once
     * more for the newest of each item.
     */
    private static String returned(Kind kind, String narrowing) {
        return select(kind) + " JOIN history h ON h.entity = " + StateParameters.of(kind.entity()) + " AND h.entity_id = w.id"
                + " WHERE w." + kind.state() + " IN (" + StateParameters.of(kind.unfinished().toArray(Enum<?>[]::new))
                + ") AND h.from_state IN (" + StateParameters.of(kind.reported(), kind.verified()) + ") AND h.to_state = "
                + StateParameters.of(kind.working()) + " AND h.login = :reviewer AND NOT EXISTS (SELECT 1 FROM history x "
                + "WHERE x.entity = " + StateParameters.of(kind.entity()) + " AND x.entity_id = w.id AND x.id > h.id "
                + "AND (x.to_state = " + StateParameters.of(kind.reported()) + " OR x.from_state IN ("
                + StateParameters.of(kind.reported(), kind.verified()) + ")))" + narrowing;
    }

    private static String select(Kind kind) {
        return "SELECT h.id AS history_id, h.entity, w.id, w.project_id, w.title, w." + kind.state()
                + " AS state, h.author_id, h.occurred_at, h.reason FROM " + kind.table() + " w";
    }

    private Map<Shape, Statements> statements() {
        // every choice of the kinds of record, the empty one among them
        List<Set<DeliverableTarget>> choices = new ArrayList<>(List.of(Set.of()));
        for (Kind kind : KINDS) {
            for (Set<DeliverableTarget> chosen : List.copyOf(choices)) {
                Set<DeliverableTarget> more = new HashSet<>(chosen);
                more.add(kind.entity());
                choices.add(Set.copyOf(more));
            }
        }
        Map<Shape, Statements> statements = new HashMap<>();
        for (ReviewWork work : ReviewWork.values()) {
            for (Set<DeliverableTarget> entities : choices) {
                for (boolean inProject : new boolean[] {false, true}) {
                    for (boolean searched : new boolean[] {false, true}) {
                        Shape shape = new Shape(work, entities, inProject, searched);
                        statements.put(shape, statements(shape));
                    }
                }
            }
        }
        return Map.copyOf(statements);
    }

    private Statements statements(Shape shape) {
        String narrowing = (shape.inProject() ? IN_PROJECT : "") + (shape.searched() ? WITH_TEXT : "");
        String items = KINDS.stream().filter(kind -> shape.entities().isEmpty() || shape.entities().contains(kind.entity()))
                .map(kind -> switch (shape.work()) {
                    case WAITING -> waiting(kind, narrowing);
                    case RETURNED -> returned(kind, narrowing);
                }).collect(Collectors.joining(" UNION ALL "));
        return new Statements("SELECT COUNT(*) FROM (" + items + ") i",
                "SELECT i.* FROM (" + items + ") i WHERE i.history_id > :after ORDER BY i.history_id");
    }

    /** The narrowing of a search: the kinds of record (none: every kind) and a part of its title or ID (none: every one). */
    public record Search(List<DeliverableTarget> entities, @Nullable String text) {

        public Search {
            entities = FilterValues.sorted(entities);
        }

        /** A search that narrows nothing. */
        public static final Search NONE = new Search(List.of(), null);
    }

    /** How many items there are of {@code work}, in one project or in all, that {@code search} finds. */
    public long count(ReviewWork work, @Nullable String project, Search search) {
        return bound(jdbc.sql(statementsOf(work, project, search).count()), project, search).query(Long.class).single();
    }

    /** The items that {@code search} finds after {@code afterHistory}, the one that waits longest first. */
    public KeysetPage<Item> page(ReviewWork work, @Nullable String project, Search search, long afterHistory, int maxRows) {
        String statement = sqlBuilder.applyLimit(statementsOf(work, project, search).page(), ":row_count");
        return KeysetPage.of(bound(jdbc.sql(statement), project, search)
                .param("after", afterHistory).param("row_count", maxRows + 1)
                .query((rs, _) -> item(rs)).list(), maxRows);
    }

    private Statements statementsOf(ReviewWork work, @Nullable String project, Search search) {
        boolean inProject = project != null && !project.isEmpty();
        return Objects.requireNonNull(
                statements.get(new Shape(work, Set.copyOf(search.entities()), inProject, search.text() != null)),
                "no statement for these kinds of record");
    }

    private static Item item(ResultSet rs) throws SQLException {
        return new Item(rs.getLong("history_id"), HistoryEntity.valueOf(rs.getString("entity")).token(), rs.getString("id"),
                rs.getString("project_id"), rs.getString("title"), rs.getString("state"), rs.getString("author_id"),
                UtcTime.readPresent(rs, "occurred_at"), rs.getString("reason"));
    }

    /** The values of the statement; a value whose condition the statement does not have is not used. */
    private static JdbcClient.StatementSpec bound(JdbcClient.StatementSpec statement, @Nullable String project, Search search) {
        String text = search.text();
        return statement.param("project", project == null ? "" : project).param("reviewer", Channel.REVIEWER.login())
                .param("text", text == null ? "" : LikePattern.contains(text));
    }
}
