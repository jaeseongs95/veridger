// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.rule.HistoryEntity;

@Repository
public class ProjectVersionRepository {

    public record Entry(String projectId, String id, String name, String description) {}

    public record Stored(String id, String name, String description) {}

    public record Item(String id, String title) {}

    public record Readiness(String id, String name, long issues, long specs, long tasks, long gates, long met) {}

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public ProjectVersionRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public List<Entry> list(List<String> projects) {
        if (projects.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT project_id, id, name, description FROM project_version
                WHERE project_id IN (:projects) ORDER BY project_id, name
                """).param("projects", projects)
                .query((rs, row) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    }

    public List<String> namesForIssue(String project, String issue) {
        return namesForIssues(project, List.of(issue)).getOrDefault(issue, List.of());
    }

    public Map<String, List<String>> namesForIssues(String project, List<String> issues) {
        return namesForItems(project, HistoryEntity.ISSUE, issues);
    }

    public Map<String, List<String>> namesForItems(String project, HistoryEntity kind, List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> out = new HashMap<>();
        String kindToken = kind.token();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT ipv.item_id, pv.name FROM project_version pv
                    JOIN project_version_item ipv ON ipv.project_id = pv.project_id AND ipv.version_id = pv.id
                    WHERE ipv.project_id = :project AND ipv.item_kind = :kind AND ipv.item_id IN (:ids)
                    ORDER BY pv.name
                    """).param("project", project).param("kind", kindToken).param("ids", chunk)
                    .query((rs, row) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }

    /**
     * Readiness of every version of a project. The links of one kind are narrowed first ({@code item_kind}), joined
     * with the table of that kind once and counted per version; a version without links of a kind (or without any
     * link) counts 0, a link whose target is gone counts nothing.
     */
    public List<Readiness> readiness(String project) {
        return jdbc.sql("""
                SELECT pv.id, pv.name, SUM(COALESCE(ik.n, 0)), SUM(COALESCE(sk.n, 0)), SUM(COALESCE(tk.n, 0)),
                       SUM(COALESCE(ck.n, 0)), SUM(COALESCE(ck.met, 0))
                FROM project_version pv
                LEFT JOIN (SELECT ref.version_id, COUNT(*) AS n FROM project_version_item ref
                           JOIN issue i ON i.project_id = ref.project_id AND i.id = ref.item_id
                           WHERE ref.project_id = :project AND ref.item_kind = 'issue'
                           GROUP BY ref.version_id) ik ON ik.version_id = pv.id
                LEFT JOIN (SELECT ref.version_id, COUNT(*) AS n FROM project_version_item ref
                           JOIN spec s ON s.project_id = ref.project_id AND s.id = ref.item_id
                           WHERE ref.project_id = :project AND ref.item_kind = 'spec'
                           GROUP BY ref.version_id) sk ON sk.version_id = pv.id
                LEFT JOIN (SELECT ref.version_id, COUNT(*) AS n FROM project_version_item ref
                           JOIN task t ON t.project_id = ref.project_id AND t.id = ref.item_id
                           WHERE ref.project_id = :project AND ref.item_kind = 'task'
                           GROUP BY ref.version_id) tk ON tk.version_id = pv.id
                LEFT JOIN (SELECT ref.version_id, COUNT(*) AS n, COUNT(CASE WHEN c.state = 'MET' THEN 1 END) AS met
                           FROM project_version_item ref
                           JOIN milestone_criterion c ON c.project_id = ref.project_id AND c.id = ref.item_id AND %s
                           WHERE ref.project_id = :project AND ref.item_kind = 'criterion'
                           GROUP BY ref.version_id) ck ON ck.version_id = pv.id
                WHERE pv.project_id = :project GROUP BY pv.id, pv.name ORDER BY pv.name, pv.id
                """.formatted(MilestoneArchiveRepository.ACTIVE)).param("project", project)
                .query((rs, row) -> new Readiness(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                        rs.getLong(5), rs.getLong(6), rs.getLong(7))).list();
    }

    public Optional<Stored> find(String project, String name) {
        return jdbc.sql("SELECT id, name, description FROM project_version WHERE project_id = :project AND name = :name")
                .param("project", project).param("name", name)
                .query((rs, row) -> new Stored(rs.getString(1), rs.getString(2), rs.getString(3))).list().stream()
                .filter(row -> Objects.equals(row.name(), name)).findFirst();
    }

    public Optional<Stored> findById(String project, String id) {
        return jdbc.sql("SELECT id, name, description FROM project_version WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id)
                .query((rs, row) -> new Stored(rs.getString(1), rs.getString(2), rs.getString(3))).optional();
    }

    /** Add the version predicate before row limits. The column and kind are fixed by the calling query. */
    static void appendItemFilter(StringBuilder sql, String projectVersionId, String itemIdColumn, HistoryEntity kind) {
        if (projectVersionId != null) {
            String itemKind = switch (kind) {
                case ISSUE -> " AND item_kind = 'issue'";
                case SPEC -> " AND item_kind = 'spec'";
                case TASK -> " AND item_kind = 'task'";
                case CRITERION -> " AND item_kind = 'criterion'";
                default -> throw new IllegalArgumentException("Unsupported project version item");
            };
            sql.append(" AND ").append(itemIdColumn)
                    .append(" IN (SELECT item_id FROM project_version_item WHERE project_id = :project")
                    .append(itemKind).append(" AND version_id = :projectVersionId)");
        }
    }

    static JdbcClient.StatementSpec bindItemFilter(JdbcClient.StatementSpec stmt, String projectVersionId) {
        return projectVersionId == null ? stmt : stmt.param("projectVersionId", projectVersionId);
    }

    public List<Stored> versionsForItem(String project, HistoryEntity kind, String item) {
        return jdbc.sql("""
                SELECT pv.id, pv.name, pv.description FROM project_version pv
                JOIN project_version_item ref ON ref.project_id = pv.project_id AND ref.version_id = pv.id
                WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id = :item
                ORDER BY pv.name
                """).param("project", project).param("kind", kind.token()).param("item", item)
                .query((rs, row) -> new Stored(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    /**
     * The versions that hold each of the items of one kind of one project, in the order of {@link #versionsForItem}
     * (by name); one select per chunk of the ids, whatever their number. An item that no version holds is not in the result.
     */
    public Map<String, List<Stored>> versionsForItems(String project, HistoryEntity kind, Collection<String> ids) {
        Map<String, List<Stored>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("""
                    SELECT ref.item_id, pv.id, pv.name, pv.description FROM project_version pv
                    JOIN project_version_item ref ON ref.project_id = pv.project_id AND ref.version_id = pv.id
                    WHERE ref.project_id = :project AND ref.item_kind = :kind AND ref.item_id IN (:ids)
                    ORDER BY ref.item_id, pv.name
                    """).param("project", project).param("kind", kind.token()).param("ids", chunk)
                    .query((rs, row) -> Map.entry(rs.getString(1),
                            new Stored(rs.getString(2), rs.getString(3), rs.getString(4))))
                    .list().forEach(entry -> out.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                            .add(entry.getValue()));
        }
        return out;
    }

    public void insert(String project, String id, String name, String description) {
        jdbc.sql("""
                INSERT INTO project_version (project_id, id, name, description)
                VALUES (:project, :id, :name, :description)
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).update();
    }

    public void update(String project, String id, String name, String description) {
        jdbc.sql("""
                UPDATE project_version SET name = :name, description = :description
                WHERE project_id = :project AND id = :id
                """).param("project", project).param("id", id).param("name", name)
                .param("description", description).update();
    }

    public boolean link(String project, String issue, String versionId) {
        return linkItem(project, HistoryEntity.ISSUE, issue, versionId);
    }

    public boolean linkItem(String project, HistoryEntity entity, String item, String versionId) {
        return jdbc.sql("""
                INSERT INTO project_version_item (project_id, item_kind, item_id, version_id)
                SELECT :project, :kind, :item, :version WHERE NOT EXISTS (
                  SELECT 1 FROM project_version_item
                  WHERE project_id = :project AND item_kind = :kind AND item_id = :item AND version_id = :version
                )
                """).param("project", project).param("kind", entity.token()).param("item", item)
                .param("version", versionId).update() != 0;
    }

    public boolean unlink(String project, String issue, String versionId) {
        return unlinkItem(project, HistoryEntity.ISSUE, issue, versionId);
    }

    public boolean unlinkItem(String project, HistoryEntity entity, String item, String versionId) {
        return jdbc.sql("""
                DELETE FROM project_version_item
                WHERE project_id = :project AND item_kind = :kind AND item_id = :item AND version_id = :version
                """).param("project", project).param("kind", entity.token()).param("item", item)
                .param("version", versionId).update() != 0;
    }

    public List<Item> items(String project, String version, HistoryEntity kind, String after, int limit) {
        String table = switch (kind) {
            case ISSUE -> "issue";
            case SPEC -> "spec";
            case TASK -> "task";
            case CRITERION -> "milestone_criterion";
            default -> throw new IllegalArgumentException("Unsupported project version item");
        };
        String title = kind == HistoryEntity.CRITERION ? "code" : "title";
        String query = """
                SELECT item.id, item.%s FROM %s item
                JOIN project_version_item ref ON ref.project_id = item.project_id AND ref.item_id = item.id
                WHERE ref.project_id = :project AND ref.version_id = :version AND ref.item_kind = :kind
                """.formatted(title, table);
        var statement = jdbc.sql(sql.applyLimit(query + (after == null ? "" : " AND item.id > :after")
                + " ORDER BY item.id", ":row_count")).param("project", project).param("version", version)
                .param("kind", kind.token()).param("row_count", limit);
        if (after != null) {
            statement.param("after", after);
        }
        return statement.query((rs, row) -> new Item(rs.getString(1), rs.getString(2))).list();
    }
}
