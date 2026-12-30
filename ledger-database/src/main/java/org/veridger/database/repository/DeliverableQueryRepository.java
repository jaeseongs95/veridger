// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The deliverables of every issue, specification and task, newest first, in keyset pages ({@code id < ?}, the id is given in the
 * order of recording); the limit is {@code max + 1} rows in the row-limit clause of the actual product ({@link SqlBuilder}). A
 * deliverable has no project column: its project and the title of its target are read from the issue, specification or task it is
 * about (a specification or task may move to another project, so the project is never read from the text of the id). No
 * attachment file is read: whether a deliverable has files is whether it names an attachment. Values are bind parameters, the SQL
 * is built from fixed fragments, and a filter that is not given is not in the statement.
 *
 * <p>The list of a project starts from the issues, the specifications and the tasks of the project (of the milestone, when one is
 * given), one branch each, and finds the deliverables of each by their target. The list of every project reads the deliverables
 * in their own order and has those whose target does not exist too.
 */
@Repository
public class DeliverableQueryRepository {

    /** The check of a deliverable a list asks for: one of the results, or no check recorded. */
    public enum CheckFilter {
        PASSED, FAILED, CANCELLED, NONE
    }

    /**
     * Optional filters, combined with AND; a null, or no value of a filter that takes several, is a filter that is not given.
     * {@code milestoneId} is used only with
     * {@code project} (a milestone belongs to one project). {@code from} is inclusive, {@code until} exclusive.
     */
    public record Filter(@Nullable ProjectId project, @Nullable String milestoneId,
            List<DeliverableTarget> targets, List<CodeValue> kinds, List<CheckFilter> checks,
            @Nullable Boolean attached, @Nullable String targetId, @Nullable Instant from, @Nullable Instant until) {

        public static final Filter NONE = new Filter(null, null, List.of(), List.of(), List.of(), null, null, null, null);

        public Filter {
            targets = FilterValues.sorted(targets);
            kinds = FilterValues.sorted(kinds, Comparator.comparing(CodeValue::value));
            checks = FilterValues.sorted(checks);
        }

        /** The text of the key of a cursor. */
        @Override
        public String toString() {
            return FilterValues.key("Filter", "project", project, "milestoneId", milestoneId,
                    "target", FilterValues.shown(targets), "kind", FilterValues.shown(kinds),
                    "check", FilterValues.shown(checks), "attached", attached, "targetId", targetId, "from", from,
                    "until", until);
        }
    }

    /** One deliverable with the project and the title of its target (both absent when the target row does not exist). */
    public record Row(long id, DeliverableTarget target, String targetId, @Nullable String projectId,
            @Nullable String targetTitle, CodeValue kind, String deliverableRef, @Nullable String location,
            @Nullable String summary, @Nullable String checkRef, @Nullable CheckResult checkResult,
            @Nullable Instant checkedAt, @Nullable String attachmentId, String recordedBy, Instant recordedAt) {
    }

    private static final String OWN_COLUMNS = "SELECT d.id, d.target_entity, d.target_id, d.kind, d.deliverable_ref, d.location, "
            + "d.summary, d.check_ref, d.check_result, d.checked_at, d.attachment_id, d.recorded_by, d.recorded_at, ";

    private static final String COLUMNS = OWN_COLUMNS + "COALESCE(i.project_id, s.project_id, t.project_id) AS project_id, "
            + "COALESCE(i.title, s.title, t.title) AS target_title ";

    private static final String TARGETS = "FROM deliverable d "
            + "LEFT JOIN issue i ON d.target_entity = " + StateParameters.of(DeliverableTarget.ISSUE) + " AND i.id = d.target_id "
            + "LEFT JOIN spec s ON d.target_entity = " + StateParameters.of(DeliverableTarget.SPEC) + " AND s.id = d.target_id "
            + "LEFT JOIN task t ON d.target_entity = " + StateParameters.of(DeliverableTarget.TASK) + " AND t.id = d.target_id";

    /**
     * The columns of a list of one project, with the place of the row: the newest deliverable comes first. In the order of the id
     * itself the database may read the deliverables of every project from the newest one until the page is full, which is all of
     * them for a project that has few.
     */
    private static final String TARGET_COLUMNS = OWN_COLUMNS + "target.project_id, target.title AS target_title, -d.id AS place";

    /** The targets of one kind in the project, or in the milestone of the project, with their deliverables. */
    private record Branch(DeliverableTarget target, String ofProject, String ofMilestone) {

        private static Branch of(DeliverableTarget target, String table) {
            String kind = StateParameters.of(target);
            String deliverables = " JOIN deliverable d ON d.target_entity = " + kind + " AND d.target_id = target.id";
            return new Branch(target,
                    " FROM " + table + " target" + deliverables + " WHERE target.project_id = :project",
                    " FROM milestone_item mi JOIN " + table + " target ON target.id = mi.item_id" + deliverables
                            + " WHERE mi.project_id = :project AND mi.milestone_id = :milestoneId AND mi.item_kind = "
                            + StateParameters.token(target.historyEntity()) + " AND target.project_id = :project");
        }
    }

    private static final List<Branch> BRANCHES = List.of(Branch.of(DeliverableTarget.ISSUE, "issue"),
            Branch.of(DeliverableTarget.SPEC, "spec"), Branch.of(DeliverableTarget.TASK, "task"));

    /** The conditions of the given filters on the deliverable itself, with their parameters; {@code first} comes before the first. */
    private static final class Conditions {
        private final StringBuilder sql = new StringBuilder();
        private final Map<String, Object> params = new HashMap<>();
        private final String first;

        private Conditions(String first, Filter filter, @Nullable String text, @Nullable Long afterId) {
            this.first = first;
            add("LOWER(d.summary) LIKE LOWER(:text) ESCAPE '\\'", "text", text == null ? null : LikePattern.contains(text));
            add("d.target_id = :targetId", "targetId", filter.targetId());
            addAny("d.kind IN (:kinds)", "kinds", filter.kinds().stream().map(CodeValue::value).toList());
            addChecks(filter.checks());
            Boolean attached = filter.attached();
            if (attached != null) {
                add(attached ? "d.attachment_id IS NOT NULL" : "d.attachment_id IS NULL");
            }
            add("d.recorded_at >= :dateFrom", "dateFrom", UtcTime.toDb(filter.from()));
            add("d.recorded_at < :dateUntil", "dateUntil", UtcTime.toDb(filter.until()));
            add("d.id < :afterId", "afterId", afterId);
        }

        /** No check result is not a value of the column, so it is a condition of its own beside the results asked for. */
        private void addChecks(List<CheckFilter> checks) {
            List<String> results = checks.stream().filter(check -> check != CheckFilter.NONE).map(CheckFilter::name).toList();
            if (!checks.contains(CheckFilter.NONE)) {
                addAny("d.check_result IN (:checks)", "checks", results);
            } else if (results.isEmpty()) {
                add("d.check_result IS NULL");
            } else {
                add("(d.check_result IN (:checks) OR d.check_result IS NULL)", "checks", results);
            }
        }

        /** The condition of an {@code IN} list, not written when there is nothing to choose from. */
        private void addAny(String condition, String name, List<String> values) {
            if (!values.isEmpty()) {
                add(condition, name, values);
            }
        }

        private void add(String condition) {
            sql.append(sql.isEmpty() ? first : " AND ").append(condition);
        }

        private void add(String condition, String name, @Nullable Object value) {
            if (value != null) {
                add(condition);
                params.put(name, value);
            }
        }
    }

    /** A statement without its order, and its parameters. */
    private record Statement(String sql, Map<String, Object> params) {

        String countSql() {
            return "SELECT COUNT(*) FROM (" + sql + ") matching";
        }
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public DeliverableQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    /** A page of the deliverables that match, newest first, after the deliverable {@code afterId} (none: the first page). */
    public KeysetPage<Row> page(Filter filter, MaxRows maxRows, @Nullable Long afterId) {
        return search(filter, null, maxRows, afterId);
    }

    /** As {@link #page}, only the deliverables whose summary contains {@code text} (none: every one). */
    public KeysetPage<Row> search(Filter filter, @Nullable String text, MaxRows maxRows, @Nullable Long afterId) {
        ProjectId project = filter.project();
        Statement matching = project == null ? ofEveryProject(COLUMNS + TARGETS, filter, text, afterId)
                : ofProject(TARGET_COLUMNS, filter, text, project, afterId);
        String order = project == null ? " ORDER BY d.id DESC" : " ORDER BY place";
        return KeysetPage.of(jdbc.sql(sqlBuilder.applyLimit(matching.sql() + order, ":row_count"))
                .params(matching.params()).param("row_count", maxRows.value() + 1)
                .query((rs, _) -> row(rs)).list(), maxRows.value());
    }

    /** How many deliverables match. */
    public long count(Filter filter) {
        return countFound(filter, null);
    }

    /** How many deliverables {@link #search} finds. */
    public long countFound(Filter filter, @Nullable String text) {
        ProjectId project = filter.project();
        Statement matching = project == null ? ofEveryProject("SELECT d.id FROM deliverable d", filter, text, null)
                : ofProject("SELECT d.id", filter, text, project, null);
        return jdbc.sql(matching.countSql()).params(matching.params())
                .query(Long.class).single();
    }

    /** The first {@code limit} deliverables that name the attachment, oldest first. */
    public List<Row> ofAttachment(String attachmentId, int limit) {
        String statement = sqlBuilder.applyLimit(COLUMNS + TARGETS + " WHERE d.attachment_id = :attachment ORDER BY d.id",
                ":row_count");
        return jdbc.sql(statement).param("attachment", attachmentId).param("row_count", limit)
                .query((rs, _) -> row(rs)).list();
    }

    private static String byId() {
        return COLUMNS + TARGETS + " WHERE d.id = :id";
    }

    /** One deliverable by its id. */
    public Optional<Row> find(long id) {
        return jdbc.sql(byId()).param("id", id)
                .query((rs, _) -> row(rs)).optional();
    }

    /** The deliverables of every project; a milestone belongs to one project and is not used. */
    private static Statement ofEveryProject(String select, Filter filter, @Nullable String text, @Nullable Long afterId) {
        Conditions given = new Conditions(" WHERE ", filter, text, afterId);
        given.addAny("d.target_entity IN (:targets)", "targets",
                filter.targets().stream().map(DeliverableTarget::name).toList());
        return new Statement(select + given.sql, given.params);
    }

    private static Statement ofProject(String select, Filter filter, @Nullable String text, ProjectId project,
            @Nullable Long afterId) {
        Conditions given = new Conditions(" AND ", filter, text, afterId);
        given.params.put("project", project.value());
        String milestoneId = filter.milestoneId();
        if (milestoneId != null) {
            given.params.put("milestoneId", milestoneId);
        }
        StringBuilder sql = new StringBuilder();
        for (Branch branch : BRANCHES) {
            if (filter.targets().isEmpty() || filter.targets().contains(branch.target())) {
                sql.append(sql.isEmpty() ? "" : " UNION ALL ").append(select)
                        .append(milestoneId == null ? branch.ofProject() : branch.ofMilestone()).append(given.sql);
            }
        }
        return new Statement(sql.toString(), given.params);
    }

    private static Row row(ResultSet rs) throws SQLException {
        String check = rs.getString("check_result");
        return new Row(rs.getLong("id"), DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("project_id"), rs.getString("target_title"), CodeValue.of(rs.getString("kind")),
                rs.getString("deliverable_ref"), rs.getString("location"), rs.getString("summary"), rs.getString("check_ref"),
                check == null ? null : CheckResult.valueOf(check), UtcTime.read(rs, "checked_at"),
                rs.getString("attachment_id"), rs.getString("recorded_by"),
                Objects.requireNonNull(UtcTime.read(rs, "recorded_at")));
    }
}
