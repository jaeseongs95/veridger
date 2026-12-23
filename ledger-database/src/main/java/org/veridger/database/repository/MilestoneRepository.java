// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;

/**
 * Unified milestones ({@code milestone}) and item memberships ({@code milestone_item}).
 */
@Repository
public class MilestoneRepository {

    /** The status is a parameter of {@link StateParameters}: a statement that holds the fragment binds them. */
    public static final String CRITERION_ARCHIVED = "EXISTS (SELECT 1 FROM milestone m "
            + "WHERE m.id = c.milestone_id AND m.status = " + StateParameters.of(MilestoneStatus.ARCHIVED) + ")";
    public static final String CRITERION_NOT_ARCHIVED = "NOT " + CRITERION_ARCHIVED;

    /**
     * A milestone of a list. {@code sortOrder} orders the milestones of a project: a new milestone gets the largest value of its
     * project plus one, so a larger value is a later milestone unless an author moved it. A value of zero or below is the
     * temporary value of an upgraded milestone that {@code ledger-cli migrate} has not numbered yet; it sorts first.
     */
    public record Entry(String projectId, String id, String name, @Nullable String description, MilestoneStatus status,
            long sortOrder) {}

    public record Stored(String id, String name, @Nullable String description, MilestoneStatus status, long sortOrder) {}

    /** A milestone as an item names it: its id and its current name. */
    public record Ref(String id, String name) {}

    /** The place of one milestone in the order of its project. */
    public record Placement(String id, String name, long sortOrder) {}

    public record Item(String id, String title, String state) {}

    public record Readiness(String id, String name, @Nullable String description, MilestoneStatus status,
            long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks,
            long criteriaTotal, long criteriaMet, long criteriaNotMet, long criteriaAwaitingVerification,
            long sortOrder, long testsUnmet, long closedUnverified) {

        /**
         * A milestone without test counts: of a project whose test gate is off, or with no linked test cases yet.
         */
        public Readiness(String id, String name, @Nullable String description, MilestoneStatus status,
                long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks,
                long criteriaTotal, long criteriaMet, long criteriaNotMet, long criteriaAwaitingVerification,
                long sortOrder) {
            this(id, name, description, status, openIssues, totalIssues, openSpecs, totalSpecs, openTasks, totalTasks,
                    criteriaTotal, criteriaMet, criteriaNotMet, criteriaAwaitingVerification, sortOrder, 0L, 0L);
        }

        public long criteriaRemaining() {
            return Math.max(0L, criteriaTotal - criteriaMet - criteriaNotMet - criteriaAwaitingVerification);
        }

        public MilestoneReadinessState readinessState() {
            return MilestoneReadinessState.classify(totalIssues, openIssues, totalSpecs, openSpecs,
                    totalTasks, openTasks, criteriaTotal, criteriaMet, testsUnmet);
        }
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public MilestoneRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sql = sql;
    }

    private static final String LIST_ALL_SQL = "SELECT project_id, id, name, description, status, sort_order FROM milestone "
            + "WHERE project_id IN (:projects) ORDER BY project_id, sort_order";
    private static final String LIST_ACTIVE_SQL = "SELECT project_id, id, name, description, status, sort_order FROM milestone "
            + "WHERE project_id IN (:projects) AND status = :active ORDER BY project_id, sort_order";
    private static final String STORED_COLUMNS = "id, name, description, status, sort_order";

    private static final String READINESS_PREFIX = """
            SELECT m.project_id, m.id, m.name, m.description, m.status, m.sort_order,
                   COALESCE(ik.open_n, 0) AS open_issues, COALESCE(ik.total_n, 0) AS total_issues,
                   COALESCE(sk.open_n, 0) AS open_specs, COALESCE(sk.total_n, 0) AS total_specs,
                   COALESCE(tk.open_n, 0) AS open_tasks, COALESCE(tk.total_n, 0) AS total_tasks,
                   COALESCE(ck.total_n, 0) AS criteria_total, COALESCE(ck.met_n, 0) AS criteria_met,
                   COALESCE(ck.not_met_n, 0) AS criteria_not_met,
                   COALESCE(ck.awaiting_n, 0) AS criteria_awaiting,
                   CASE WHEN COALESCE(atc.val_text, dtc.default_val) = %1$s AND COALESCE(atg.val_text, dtg.default_val) = %1$s
                        AND ts.milestone_id IS NOT NULL
                        THEN ts.member_count - ts.pass_count - ts.waived_count ELSE 0 END AS tests_unmet,
                   COALESCE(ik.unverified_n, 0) + COALESCE(sk.unverified_n, 0) + COALESCE(tk.unverified_n, 0)
                       AS closed_unverified
            FROM milestone m
            LEFT JOIN (
                SELECT ref.milestone_id,
                       COUNT(CASE WHEN i.status NOT IN (%2$s) THEN 1 END) AS open_n,
                       COUNT(CASE WHEN i.status IN (%13$s) THEN 1 END) AS unverified_n,
                       COUNT(*) AS total_n
                FROM milestone_item ref
                JOIN issue i ON i.project_id = ref.project_id AND i.id = ref.item_id
                WHERE ref.project_id IN (:projects) AND ref.item_kind = %3$s
                GROUP BY ref.milestone_id
            ) ik ON ik.milestone_id = m.id
            LEFT JOIN (
                SELECT ref.milestone_id,
                       COUNT(CASE WHEN s.status NOT IN (%4$s) THEN 1 END) AS open_n,
                       COUNT(CASE WHEN s.status IN (%14$s) THEN 1 END) AS unverified_n,
                       COUNT(*) AS total_n
                FROM milestone_item ref
                JOIN spec s ON s.project_id = ref.project_id AND s.id = ref.item_id
                WHERE ref.project_id IN (:projects) AND ref.item_kind = %5$s
                GROUP BY ref.milestone_id
            ) sk ON sk.milestone_id = m.id
            LEFT JOIN (
                SELECT ref.milestone_id,
                       COUNT(CASE WHEN t.state NOT IN (%6$s) THEN 1 END) AS open_n,
                       COUNT(CASE WHEN t.state IN (%15$s) THEN 1 END) AS unverified_n,
                       COUNT(*) AS total_n
                FROM milestone_item ref
                JOIN task t ON t.project_id = ref.project_id AND t.id = ref.item_id
                WHERE ref.project_id IN (:projects) AND ref.item_kind = %7$s
                GROUP BY ref.milestone_id
            ) tk ON tk.milestone_id = m.id
            LEFT JOIN (
                SELECT c.milestone_id,
                       COUNT(*) AS total_n,
                       COUNT(CASE WHEN c.state = %8$s THEN 1 END) AS met_n,
                       COUNT(CASE WHEN c.state = %9$s THEN 1 END) AS not_met_n,
                       COUNT(CASE WHEN c.state = %10$s THEN 1 END) AS awaiting_n
                FROM milestone_criterion c
                WHERE c.project_id IN (:projects)
                GROUP BY c.milestone_id
            ) ck ON ck.milestone_id = m.id
            LEFT JOIN test_ms_summary ts ON ts.project_id = m.project_id AND ts.milestone_id = m.id
            LEFT JOIN project_attr atc ON atc.project_id = m.project_id AND atc.attr_name = %11$s
            LEFT JOIN project_attr_def dtc ON dtc.attr_name = %11$s
            LEFT JOIN project_attr atg ON atg.project_id = m.project_id AND atg.attr_name = %12$s
            LEFT JOIN project_attr_def dtg ON dtg.attr_name = %12$s
            WHERE m.project_id IN (:projects)""".formatted(StateParameters.ON,
            StateParameters.of(IssueStatus.VERIFIED, IssueStatus.NOT_AN_ISSUE, IssueStatus.MERGED),
            StateParameters.token(HistoryEntity.ISSUE),
            StateParameters.of(SpecStatus.VERIFIED, SpecStatus.CANCELLED),
            StateParameters.token(HistoryEntity.SPEC),
            StateParameters.of(TaskState.VERIFIED, TaskState.CANCELLED),
            StateParameters.token(HistoryEntity.TASK),
            StateParameters.of(CriterionState.MET), StateParameters.of(CriterionState.NOT_MET),
            StateParameters.of(CriterionState.COMPLETED),
            StateParameters.flag(ProjectAttrDef.TEST_CASES), StateParameters.flag(ProjectAttrDef.TEST_GATE),
            StateParameters.of(IssueStatus.NOT_AN_ISSUE, IssueStatus.MERGED), StateParameters.of(SpecStatus.CANCELLED),
            StateParameters.of(TaskState.CANCELLED));
    private static final String READINESS_ALL_SQL = READINESS_PREFIX + " ORDER BY m.project_id, m.sort_order";
    private static final String READINESS_ACTIVE_SQL = READINESS_PREFIX
            + " AND m.status = :active ORDER BY m.project_id, m.sort_order";

    /** The milestones of {@code projects}, each project's in its sort order (the earliest first). */
    public List<Entry> list(@Nullable Collection<String> projects, boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return List.of();
        }
        String query = includeInactive ? LIST_ALL_SQL : LIST_ACTIVE_SQL;
        List<Entry> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(projects)) {
            out.addAll(jdbc.sql(query).param("projects", chunk).param("active", MilestoneStatus.ACTIVE.token())
                    .query((rs, _) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), MilestoneStatus.valueOf(rs.getString(5)), rs.getLong(6)))
                    .list());
        }
        return out;
    }

    public List<Readiness> readiness(String project, boolean includeInactive) {
        return readinessForProjects(List.of(project), includeInactive).getOrDefault(project, List.of());
    }

    /**
     * Aggregated blocker and release-gate readiness metrics for all matching milestones across {@code projects}, each
     * project's in its sort order (the earliest first).
     */
    public Map<String, List<Readiness>> readinessForProjects(@Nullable Collection<String> projects,
            boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return Map.of();
        }
        String query = includeInactive ? READINESS_ALL_SQL : READINESS_ACTIVE_SQL;
        Map<String, List<Readiness>> out = new LinkedHashMap<>();
        // READINESS_PREFIX binds :projects five times, so chunk size accounts for all five occurrences.
        for (List<String> chunk : InLists.chunks(projects, 5)) {
            jdbc.sql(query).param("projects", chunk).param("active", MilestoneStatus.ACTIVE.token())
                    .query((rs, _) -> Map.entry(rs.getString("project_id"), new Readiness(
                            rs.getString("id"), rs.getString("name"), rs.getString("description"),
                            MilestoneStatus.valueOf(rs.getString("status")),
                            rs.getLong("open_issues"), rs.getLong("total_issues"),
                            rs.getLong("open_specs"), rs.getLong("total_specs"),
                            rs.getLong("open_tasks"), rs.getLong("total_tasks"),
                            rs.getLong("criteria_total"), rs.getLong("criteria_met"),
                            rs.getLong("criteria_not_met"), rs.getLong("criteria_awaiting"),
                            rs.getLong("sort_order"), rs.getLong("tests_unmet"),
                            rs.getLong("closed_unverified"))))
                    .list()
                    .forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    public Map<String, List<String>> namesForItems(String project, HistoryEntity kind,
            @Nullable Collection<String> ids) {
        return refsForItems(project, kind, ids).entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey, e -> e.getValue().stream().map(Ref::name).toList()));
    }

    /** The milestones (id and current name, by name) that hold each item of {@code ids} of the project. */
    public Map<String, List<Ref>> refsForItems(String project, HistoryEntity kind, @Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        requireLinkableKind(kind);
        Map<String, List<Ref>> out = new HashMap<>();
        String kindToken = kind.token();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT mi.item_id, m.id, m.name FROM milestone m
                    JOIN milestone_item mi ON mi.project_id = m.project_id AND mi.milestone_id = m.id
                    WHERE mi.project_id = :project AND mi.item_kind = :kind AND mi.item_id IN (:ids)
                    ORDER BY m.name
                    """).param("project", project).param("kind", kindToken).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), new Ref(rs.getString(2), rs.getString(3))))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    public List<Stored> milestonesForItem(String project, HistoryEntity kind, String item) {
        requireLinkableKind(kind);
        return jdbc.sql("""
                SELECT m.id, m.name, m.description, m.status, m.sort_order FROM milestone m
                JOIN milestone_item ref ON ref.project_id = m.project_id AND ref.milestone_id = m.id
                WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id = :item
                ORDER BY m.name
                """).param("project", project).param("kind", kind.token()).param("item", item)
                .query((rs, _) -> mapStored(rs)).list();
    }

    /**
     * Returns milestones linked to each item ID in {@code ids}, ordered by milestone name.
     */
    public Map<String, List<Stored>> milestonesForItems(String project, HistoryEntity kind,
            @Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        requireLinkableKind(kind);
        Map<String, List<Stored>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT ref.item_id, m.id, m.name, m.description, m.status, m.sort_order FROM milestone m
                    JOIN milestone_item ref ON ref.project_id = m.project_id AND ref.milestone_id = m.id
                    WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id IN (:ids)
                    ORDER BY ref.item_id, m.name
                    """).param("project", project).param("kind", kind.token()).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), mapStored(rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getLong(6))))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out;
    }

    public Optional<Stored> find(String project, String name) {
        return jdbc.sql("SELECT " + STORED_COLUMNS + " FROM milestone WHERE project_id = :project AND name = :name")
                .param("project", project).param("name", name)
                .query((rs, _) -> mapStored(rs)).optional();
    }

    /** The current names of the milestones of {@code ids} (by id); an id without a milestone is left out. */
    public Map<String, String> names(Collection<String> ids) {
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT id, name FROM milestone WHERE id IN (:ids)").param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                    .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return out;
    }

    /** The projects that have at least one milestone, in the order of their ids. */
    public List<String> projectsWithMilestones() {
        return jdbc.sql("SELECT DISTINCT project_id FROM milestone ORDER BY project_id")
                .query((rs, _) -> rs.getString(1)).list();
    }

    public Optional<Stored> findById(String project, String id) {
        return jdbc.sql("SELECT " + STORED_COLUMNS + " FROM milestone WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id)
                .query((rs, _) -> mapStored(rs)).optional();
    }

    /**
     * Adds an ACTIVE milestone after every other milestone of its project: its sort order is the largest of the project plus one
     * (1 when the project has none above zero), read and written by one statement. Two additions to one project must not run
     * at once: every caller pins the project first (Tier 1), so the second reads the largest value the first committed; the
     * unique key {@code (project_id, sort_order)} refuses a caller that did not ({@code DuplicateKeyException}).
     *
     * @return the sort order the milestone got
     */
    public long insert(String project, String id, String name, @Nullable String description) {
        jdbc.sql("""
                INSERT INTO milestone (project_id, id, name, description, status, sort_order)
                SELECT :project, :id, :name, :description, :active, COALESCE(MAX(CASE WHEN m.sort_order > 0
                  THEN m.sort_order END), 0) + 1
                FROM milestone m WHERE m.project_id = :project
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).param("active", MilestoneStatus.ACTIVE.token()).update();
        return jdbc.sql("SELECT sort_order FROM milestone WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id).query(Long.class).single();
    }

    /**
     * Writes the name and description of the milestone: one row. The criteria refer to the milestone by its id, so a rename
     * writes and locks no criterion.
     */
    public void update(String project, String id, String name, @Nullable String description) {
        jdbc.sql("""
                UPDATE milestone SET name = :name, description = :description
                WHERE project_id = :project AND id = :id
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).update();
    }

    /** The milestones of {@code project} in their sort order, the earliest first (ties, which the key forbids, by id). */
    public List<Placement> placements(String project) {
        return jdbc.sql("SELECT id, name, sort_order FROM milestone WHERE project_id = :project ORDER BY sort_order, id")
                .param("project", project)
                .query((rs, _) -> new Placement(rs.getString(1), rs.getString(2), rs.getLong(3))).list();
    }

    /**
     * Gives the milestones of {@code project} the sort orders of {@code order} (milestone id to its new value; the values are
     * above zero and distinct, and differ from the value of every milestone not in {@code order}). The unique key is checked
     * after each statement, so a row cannot simply take the value another row still holds: the rows are moved in two steps,
     * first below the lowest value of the project ({@code floor - value}, distinct and held by no row, also when temporary
     * values of an upgrade are left), then to their new value, which no row holds any more. The caller holds the project pin
     * (Tier 1), so no other change of the project's order runs in between.
     *
     * @return the number of milestones whose value was written
     */
    public int renumber(String project, Map<String, Long> order) {
        if (order.isEmpty()) {
            return 0;
        }
        long floor = Math.min(0L, jdbc.sql("SELECT COALESCE(MIN(sort_order), 0) FROM milestone WHERE project_id = :project")
                .param("project", project).query(Long.class).single());
        String step = "UPDATE milestone SET sort_order = :value WHERE project_id = :project AND id = :id";
        for (var entry : order.entrySet()) {
            jdbc.sql(step).param("value", floor - entry.getValue()).param("project", project)
                    .param("id", entry.getKey()).update();
        }
        int changed = 0;
        for (var entry : order.entrySet()) {
            changed += jdbc.sql(step).param("value", entry.getValue()).param("project", project)
                    .param("id", entry.getKey()).update();
        }
        return changed;
    }

    /** The projects with a milestone that is not numbered yet (a sort order of zero or below), in the order of their ids. */
    public List<String> projectsToNumber() {
        return jdbc.sql("SELECT DISTINCT project_id FROM milestone WHERE sort_order <= 0 ORDER BY project_id")
                .query((rs, _) -> rs.getString(1)).list();
    }

    public boolean updateStatus(String project, String id, MilestoneStatus status) {
        return jdbc.sql("""
                UPDATE milestone SET status = :status
                WHERE project_id = :project AND id = :id AND status <> :status
                """).param("project", project).param("id", id).param("status", status.name()).update() != 0;
    }

    public boolean linkItem(String project, HistoryEntity entity, String item, String milestoneId) {
        requireLinkableKind(entity);
        return jdbc.sql("""
                INSERT INTO milestone_item (project_id, item_kind, item_id, milestone_id)
                SELECT m.project_id, :kind, :item, m.id
                FROM milestone m
                WHERE m.project_id = :project AND m.id = :milestoneId
                  AND NOT EXISTS (
                    SELECT 1 FROM milestone_item ref
                    WHERE ref.project_id = m.project_id AND ref.item_kind = :kind
                      AND ref.item_id = :item AND ref.milestone_id = m.id
                  )
                """).param("project", project).param("kind", entity.token()).param("item", item)
                .param("milestoneId", milestoneId).update() != 0;
    }

    public boolean unlinkItem(String project, HistoryEntity entity, String item, String milestoneId) {
        requireLinkableKind(entity);
        return jdbc.sql("""
                DELETE FROM milestone_item
                WHERE project_id = :project AND item_kind = :kind AND item_id = :item AND milestone_id = :milestoneId
                """).param("project", project).param("kind", entity.token()).param("item", item)
                .param("milestoneId", milestoneId).update() != 0;
    }

    public int unlinkAllForItem(String project, HistoryEntity entity, String item) {
        requireLinkableKind(entity);
        return jdbc.sql("""
                DELETE FROM milestone_item
                WHERE project_id = :project AND item_kind = :kind AND item_id = :item
                """).param("project", project).param("kind", entity.token()).param("item", item).update();
    }

    public List<Item> items(String project, String milestoneId, HistoryEntity kind, @Nullable String after, int limit) {
        if (kind == HistoryEntity.CRITERION) {
            String query = "SELECT id, code, state FROM milestone_criterion "
                    + "WHERE project_id = :project AND milestone_id = :milestoneId";
            var statement = jdbc.sql(sql.applyLimit(query + (after == null ? "" : " AND id > :after")
                    + " ORDER BY id", ":row_count")).param("project", project).param("milestoneId", milestoneId)
                    .param("row_count", limit);
            if (after != null) {
                statement.param("after", after);
            }
            return statement.query((rs, _) -> new Item(rs.getString(1), rs.getString(2), rs.getString(3))).list();
        }
        requireLinkableKind(kind);
        String table = kind.token();
        String stateCol = kind == HistoryEntity.TASK ? "state" : "status";
        String query = """
                SELECT item.id, item.title, item.%s FROM %s item
                JOIN milestone_item ref ON ref.project_id = item.project_id AND ref.item_id = item.id
                WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId AND ref.item_kind = :kind
                """.formatted(stateCol, table);
        var statement = jdbc.sql(sql.applyLimit(query + (after == null ? "" : " AND item.id > :after")
                + " ORDER BY item.id", ":row_count")).param("project", project).param("milestoneId", milestoneId)
                .param("kind", kind.token()).param("row_count", limit);
        if (after != null) {
            statement.param("after", after);
        }
        return statement.query((rs, _) -> new Item(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    /**
     * Adds the milestone item filter predicate for issue, spec, task or decision record queries; the statement binds the
     * parameters of {@link StateParameters}.
     */
    static void appendItemFilter(StringBuilder sql, @Nullable String milestoneId, HistoryEntity kind) {
        if (milestoneId != null) {
            requireLinkableKind(kind);
            sql.append(" AND id IN (SELECT item_id FROM milestone_item WHERE project_id = :project AND item_kind = ")
                    .append(StateParameters.token(kind)).append(" AND milestone_id = :milestoneId)");
        }
    }

    static JdbcClient.StatementSpec bindItemFilter(JdbcClient.StatementSpec stmt, @Nullable String milestoneId) {
        return milestoneId == null ? stmt : stmt.param("milestoneId", milestoneId);
    }

    private static void requireLinkableKind(HistoryEntity kind) {
        if (kind != HistoryEntity.ISSUE && kind != HistoryEntity.SPEC && kind != HistoryEntity.TASK
                && kind != HistoryEntity.ADR) {
            throw new IllegalArgumentException("Unsupported milestone item: " + kind);
        }
    }

    private static Stored mapStored(java.sql.ResultSet rs) throws java.sql.SQLException {
        return mapStored(rs.getString("id"), rs.getString("name"), rs.getString("description"),
                rs.getString("status"), rs.getLong("sort_order"));
    }

    private static Stored mapStored(String id, String name, @Nullable String description, String status,
            long sortOrder) {
        return new Stored(id, name, description, MilestoneStatus.valueOf(status), sortOrder);
    }
}
