// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;

/**
 * Unified milestones ({@code milestone}) and item memberships ({@code milestone_item}).
 */
@Repository
public class MilestoneRepository {

    public static final String CRITERION_ARCHIVED = "EXISTS (SELECT 1 FROM milestone m "
            + "WHERE m.id = c.milestone_id AND m.status = 'ARCHIVED')";
    public static final String CRITERION_NOT_ARCHIVED = "NOT " + CRITERION_ARCHIVED;

    public record Entry(String projectId, String id, String name, String description, MilestoneStatus status) {}

    public record Stored(String id, String name, String description, MilestoneStatus status) {}

    public record Item(String id, String title, String state) {}

    public record Readiness(String id, String name, String description, MilestoneStatus status,
            long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks,
            long criteriaTotal, long criteriaMet, long criteriaNotMet, long criteriaAwaitingVerification) {

        public long criteriaRemaining() {
            return Math.max(0L, criteriaTotal - criteriaMet - criteriaNotMet - criteriaAwaitingVerification);
        }

        public MilestoneReadinessState readinessState() {
            return MilestoneReadinessState.classify(totalIssues, openIssues, totalSpecs, openSpecs,
                    totalTasks, openTasks, criteriaTotal, criteriaMet);
        }
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public MilestoneRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    private static final String LIST_ALL_SQL = "SELECT project_id, id, name, description, status FROM milestone "
            + "WHERE project_id IN (:projects) ORDER BY project_id, name";
    private static final String LIST_ACTIVE_SQL = "SELECT project_id, id, name, description, status FROM milestone "
            + "WHERE project_id IN (:projects) AND status = 'ACTIVE' ORDER BY project_id, name";

    private static final String READINESS_PREFIX = """
            SELECT m.project_id, m.id, m.name, m.description, m.status,
                   COALESCE(ik.open_n, 0) AS open_issues, COALESCE(ik.total_n, 0) AS total_issues,
                   COALESCE(sk.open_n, 0) AS open_specs, COALESCE(sk.total_n, 0) AS total_specs,
                   COALESCE(tk.open_n, 0) AS open_tasks, COALESCE(tk.total_n, 0) AS total_tasks,
                   COALESCE(ck.total_n, 0) AS criteria_total, COALESCE(ck.met_n, 0) AS criteria_met,
                   COALESCE(ck.not_met_n, 0) AS criteria_not_met,
                   COALESCE(ck.awaiting_n, 0) AS criteria_awaiting
            FROM milestone m
            LEFT JOIN (
                SELECT ref.milestone_id,
                       COUNT(CASE WHEN i.status NOT IN ('VERIFIED', 'NOT_AN_ISSUE', 'MERGED') THEN 1 END) AS open_n,
                       COUNT(*) AS total_n
                FROM milestone_item ref
                JOIN issue i ON i.project_id = ref.project_id AND i.id = ref.item_id
                WHERE ref.project_id IN (:projects) AND ref.item_kind = 'issue'
                GROUP BY ref.milestone_id
            ) ik ON ik.milestone_id = m.id
            LEFT JOIN (
                SELECT ref.milestone_id,
                       COUNT(CASE WHEN s.status NOT IN ('VERIFIED', 'CANCELLED') THEN 1 END) AS open_n,
                       COUNT(*) AS total_n
                FROM milestone_item ref
                JOIN spec s ON s.project_id = ref.project_id AND s.id = ref.item_id
                WHERE ref.project_id IN (:projects) AND ref.item_kind = 'spec'
                GROUP BY ref.milestone_id
            ) sk ON sk.milestone_id = m.id
            LEFT JOIN (
                SELECT ref.milestone_id,
                       COUNT(CASE WHEN t.state NOT IN ('VERIFIED', 'CANCELLED') THEN 1 END) AS open_n,
                       COUNT(*) AS total_n
                FROM milestone_item ref
                JOIN task t ON t.project_id = ref.project_id AND t.id = ref.item_id
                WHERE ref.project_id IN (:projects) AND ref.item_kind = 'task'
                GROUP BY ref.milestone_id
            ) tk ON tk.milestone_id = m.id
            LEFT JOIN (
                SELECT c.milestone_id,
                       COUNT(*) AS total_n,
                       COUNT(CASE WHEN c.state = 'MET' THEN 1 END) AS met_n,
                       COUNT(CASE WHEN c.state = 'NOT_MET' THEN 1 END) AS not_met_n,
                       COUNT(CASE WHEN c.state = 'COMPLETED' THEN 1 END) AS awaiting_n
                FROM milestone_criterion c
                WHERE c.project_id IN (:projects) AND c.milestone_id IS NOT NULL
                GROUP BY c.milestone_id
            ) ck ON ck.milestone_id = m.id
            WHERE m.project_id IN (:projects)""";
    private static final String READINESS_ALL_SQL = READINESS_PREFIX + " ORDER BY m.project_id, m.name, m.id";
    private static final String READINESS_ACTIVE_SQL = READINESS_PREFIX
            + " AND m.status = 'ACTIVE' ORDER BY m.project_id, m.name, m.id";

    public List<Entry> list(Collection<String> projects, boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return List.of();
        }
        String query = includeInactive ? LIST_ALL_SQL : LIST_ACTIVE_SQL;
        List<Entry> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(projects)) {
            out.addAll(jdbc.sql(query).param("projects", chunk)
                    .query((rs, row) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), MilestoneStatus.valueOf(rs.getString(5))))
                    .list());
        }
        return out;
    }

    public List<Readiness> readiness(String project, boolean includeInactive) {
        return readinessForProjects(List.of(project), includeInactive).getOrDefault(project, List.of());
    }

    /**
     * Aggregated blocker and release-gate readiness metrics for all matching milestones across {@code projects}.
     */
    public Map<String, List<Readiness>> readinessForProjects(Collection<String> projects, boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return Map.of();
        }
        String query = includeInactive ? READINESS_ALL_SQL : READINESS_ACTIVE_SQL;
        Map<String, List<Readiness>> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(projects)) {
            jdbc.sql(query).param("projects", chunk)
                    .query((rs, row) -> Map.entry(rs.getString("project_id"), new Readiness(
                            rs.getString("id"), rs.getString("name"), rs.getString("description"),
                            MilestoneStatus.valueOf(rs.getString("status")),
                            rs.getLong("open_issues"), rs.getLong("total_issues"),
                            rs.getLong("open_specs"), rs.getLong("total_specs"),
                            rs.getLong("open_tasks"), rs.getLong("total_tasks"),
                            rs.getLong("criteria_total"), rs.getLong("criteria_met"),
                            rs.getLong("criteria_not_met"), rs.getLong("criteria_awaiting"))))
                    .list()
                    .forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    public List<String> namesForItem(String project, HistoryEntity kind, String itemId) {
        return namesForItems(project, kind, List.of(itemId)).getOrDefault(itemId, List.of());
    }

    public Map<String, List<String>> namesForItems(String project, HistoryEntity kind, Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        requireLinkableKind(kind);
        Map<String, List<String>> out = new HashMap<>();
        String kindToken = kind.token();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT mi.item_id, m.name FROM milestone m
                    JOIN milestone_item mi ON mi.project_id = m.project_id AND mi.milestone_id = m.id
                    WHERE mi.project_id = :project AND mi.item_kind = :kind AND mi.item_id IN (:ids)
                    ORDER BY m.name
                    """).param("project", project).param("kind", kindToken).param("ids", chunk)
                    .query((rs, row) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    public List<Stored> milestonesForItem(String project, HistoryEntity kind, String item) {
        requireLinkableKind(kind);
        return jdbc.sql("""
                SELECT m.id, m.name, m.description, m.status FROM milestone m
                JOIN milestone_item ref ON ref.project_id = m.project_id AND ref.milestone_id = m.id
                WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id = :item
                ORDER BY m.name
                """).param("project", project).param("kind", kind.token()).param("item", item)
                .query((rs, row) -> mapStored(rs)).list();
    }

    /**
     * Returns milestones linked to each item ID in {@code ids}, ordered by milestone name.
     */
    public Map<String, List<Stored>> milestonesForItems(String project, HistoryEntity kind, Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        requireLinkableKind(kind);
        Map<String, List<Stored>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT ref.item_id, m.id, m.name, m.description, m.status FROM milestone m
                    JOIN milestone_item ref ON ref.project_id = m.project_id AND ref.milestone_id = m.id
                    WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id IN (:ids)
                    ORDER BY ref.item_id, m.name
                    """).param("project", project).param("kind", kind.token()).param("ids", chunk)
                    .query((rs, row) -> Map.entry(rs.getString(1), mapStored(rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5))))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out;
    }

    public Optional<Stored> find(String project, String name) {
        return jdbc.sql("SELECT id, name, description, status FROM milestone WHERE project_id = :project AND name = :name")
                .param("project", project).param("name", name)
                .query((rs, row) -> mapStored(rs)).list().stream()
                .filter(row -> Objects.equals(row.name(), name)).findFirst();
    }

    /** The projects that have at least one milestone, in the order of their ids. */
    public List<String> projectsWithMilestones() {
        return jdbc.sql("SELECT DISTINCT project_id FROM milestone ORDER BY project_id").query(String.class).list();
    }

    public Optional<Stored> findById(String project, String id) {
        return jdbc.sql("SELECT id, name, description, status FROM milestone WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id)
                .query((rs, row) -> mapStored(rs)).optional();
    }

    public void insert(String project, String id, String name, String description) {
        jdbc.sql("""
                INSERT INTO milestone (project_id, id, name, description, status)
                VALUES (:project, :id, :name, :description, 'ACTIVE')
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).update();
    }

    /**
     * Writes the name and description of the milestone, and the name kept by its criteria. A criterion row is written only
     * when its name changes: an edit that keeps the name writes and locks no criterion, so it does not wait for one after the
     * caller took its grants (the criteria of a rename are pinned before the grants, {@code BatchLockPlanner}).
     */
    public void update(String project, String id, String name, String description) {
        jdbc.sql("""
                UPDATE milestone SET name = :name, description = :description
                WHERE project_id = :project AND id = :id
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).update();
        jdbc.sql("""
                UPDATE milestone_criterion SET milestone_name = :name
                WHERE project_id = :project AND milestone_id = :id AND milestone_name <> :name
                """).param("project", project).param("id", id).param("name", name).update();
    }

    /** Returns all criterion IDs belonging to the given milestone in canonical order, for Tier 5 lock planning. */
    public List<String> criterionIds(String project, String milestoneId) {
        return jdbc.sql("""
                SELECT id FROM milestone_criterion
                WHERE project_id = :project AND milestone_id = :milestoneId
                ORDER BY id
                """).param("project", project).param("milestoneId", milestoneId).query(String.class).list();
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
                SELECT :project, :kind, :item, :milestoneId WHERE NOT EXISTS (
                  SELECT 1 FROM milestone_item
                  WHERE project_id = :project AND item_kind = :kind AND item_id = :item AND milestone_id = :milestoneId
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

    public List<Item> items(String project, String milestoneId, HistoryEntity kind, String after, int limit) {
        if (kind == HistoryEntity.CRITERION) {
            String query = "SELECT id, code, state FROM milestone_criterion "
                    + "WHERE project_id = :project AND milestone_id = :milestoneId";
            var statement = jdbc.sql(sql.applyLimit(query + (after == null ? "" : " AND id > :after")
                    + " ORDER BY id", ":row_count")).param("project", project).param("milestoneId", milestoneId)
                    .param("row_count", limit);
            if (after != null) {
                statement.param("after", after);
            }
            return statement.query((rs, row) -> new Item(rs.getString(1), rs.getString(2), rs.getString(3))).list();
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
        return statement.query((rs, row) -> new Item(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    /** Adds the milestone item filter predicate for issue, spec, task or decision record queries. */
    static void appendItemFilter(StringBuilder sql, String milestoneId, String itemIdColumn, HistoryEntity kind) {
        if (milestoneId != null) {
            requireLinkableKind(kind);
            String itemKind = switch (kind) {
                case ISSUE -> " AND item_kind = 'issue'";
                case SPEC -> " AND item_kind = 'spec'";
                case TASK -> " AND item_kind = 'task'";
                case ADR -> " AND item_kind = 'adr'";
                default -> throw new IllegalArgumentException("Unsupported milestone item: " + kind);
            };
            sql.append(" AND ").append(itemIdColumn)
                    .append(" IN (SELECT item_id FROM milestone_item WHERE project_id = :project")
                    .append(itemKind).append(" AND milestone_id = :milestoneId)");
        }
    }

    static JdbcClient.StatementSpec bindItemFilter(JdbcClient.StatementSpec stmt, String milestoneId) {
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
                rs.getString("status"));
    }

    private static Stored mapStored(String id, String name, String description, String status) {
        return new Stored(id, name, description, MilestoneStatus.valueOf(status));
    }
}
