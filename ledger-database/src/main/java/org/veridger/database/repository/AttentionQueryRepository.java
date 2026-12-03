// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * The items that need attention, of one project (and optionally one milestone) or of all, optionally of one kind,
 * in keyset pages ordered by kind and id ({@code kind > ? OR (kind = ? AND id > ?)}).
 */
@Repository
public class AttentionQueryRepository {

    /** One item: its kind, the id of the issue, spec, task, or criterion and its project. */
    public record Item(AttentionKind kind, String id, String projectId) {
    }

    /** Position after the last row of a page. */
    public record Position(AttentionKind kind, String id) {
    }

    /** Bounded count for one attention kind without hydrating full result rows. */
    public record BoundedCount(int count, boolean atLeast) {
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public AttentionQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<Item> page(ProjectId project, AttentionKind kind, MaxRows maxRows, Position after) {
        return page(project, kind, null, maxRows, after);
    }

    public KeysetPage<Item> page(ProjectId project, AttentionKind kind, String milestoneId, MaxRows maxRows,
            Position after) {
        boolean hasProject = project != null;
        boolean hasMilestone = milestoneId != null;
        if (hasMilestone && !hasProject) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (kind != null) {
            boolean bindAfterId = false;
            if (after != null) {
                int cmp = kind.name().compareTo(after.kind().name());
                if (cmp < 0) {
                    return new KeysetPage<>(List.of(), false);
                }
                bindAfterId = (cmp == 0);
            }
            String sql = AttentionSql.branch(kind, hasProject, hasMilestone, bindAfterId) + " ORDER BY id";
            JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                    .param("row_count", maxRows.value() + 1);
            spec = bindScope(spec, project, milestoneId);
            if (bindAfterId) {
                spec = spec.param("afterId", after.id());
            }
            List<Item> fetched = spec.query((rs, n) -> new Item(AttentionKind.valueOf(rs.getString("kind")),
                    rs.getString("id"), rs.getString("project_id"))).list();
            return KeysetPage.of(fetched, maxRows.value());
        }
        List<String> branches = new ArrayList<>();
        boolean bindAfterId = false;
        for (AttentionKind candidate : AttentionKind.values()) {
            if (after != null) {
                int cmp = candidate.name().compareTo(after.kind().name());
                if (cmp < 0) {
                    continue;
                }
                if (cmp == 0) {
                    branches.add(AttentionSql.branch(candidate, hasProject, hasMilestone, true));
                    bindAfterId = true;
                    continue;
                }
            }
            branches.add(AttentionSql.branch(candidate, hasProject, hasMilestone, false));
        }
        if (branches.isEmpty()) {
            return new KeysetPage<>(List.of(), false);
        }
        String sql = "SELECT kind, id, project_id FROM (" + String.join(" UNION ALL ", branches)
                + ") a ORDER BY kind, id";
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows.value() + 1);
        spec = bindScope(spec, project, milestoneId);
        if (bindAfterId) {
            spec = spec.param("afterId", after.id());
        }
        List<Item> fetched = spec.query((rs, n) -> new Item(AttentionKind.valueOf(rs.getString("kind")),
                rs.getString("id"), rs.getString("project_id"))).list();
        return KeysetPage.of(fetched, maxRows.value());
    }

    /**
     * Counts each attention kind up to {@code cap} without hydrating rows or building cursors.
     */
    public Map<AttentionKind, BoundedCount> counts(ProjectId project, int cap) {
        return counts(project, cap, EnumSet.allOf(AttentionKind.class), null);
    }

    /** Counts only the requested {@code kinds} up to {@code cap} without hydrating rows or building cursors. */
    public Map<AttentionKind, BoundedCount> counts(ProjectId project, int cap, Set<AttentionKind> kinds) {
        return counts(project, cap, kinds, null);
    }

    /** Counts only the requested {@code kinds} up to {@code cap}, optionally filtered by milestone. */
    public Map<AttentionKind, BoundedCount> counts(ProjectId project, int cap, Set<AttentionKind> kinds,
            String milestoneId) {
        if (cap < 1) {
            throw new IllegalArgumentException("cap must be at least 1");
        }
        if (kinds == null || kinds.isEmpty()) {
            return Map.of();
        }
        boolean hasProject = project != null;
        boolean hasMilestone = milestoneId != null;
        if (hasMilestone && !hasProject) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        Map<AttentionKind, BoundedCount> result = new EnumMap<>(AttentionKind.class);
        for (AttentionKind kind : AttentionKind.values()) {
            if (!kinds.contains(kind)) {
                continue;
            }
            JdbcClient.StatementSpec spec = jdbc.sql(AttentionSql.countLimited(sqlBuilder, kind, hasProject, hasMilestone))
                    .param("row_count", cap + 1);
            spec = bindScope(spec, project, milestoneId);
            long fetched = spec.query(Long.class).single();
            boolean truncated = fetched > cap;
            result.put(kind, new BoundedCount((int) Math.min(fetched, cap), truncated));
        }
        return result;
    }

    private static JdbcClient.StatementSpec bindScope(JdbcClient.StatementSpec spec, ProjectId project,
            String milestoneId) {
        if (project != null) {
            spec = spec.param("project", project.value());
        }
        if (milestoneId != null) {
            spec = spec.param("milestoneId", milestoneId);
        }
        return spec;
    }
}
