// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.repository.AttentionSql.ProjectScope;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * The items that need attention, of one project (and optionally one milestone) or of all, optionally of one kind,
 * in keyset pages ordered by kind and id ({@code kind > ? OR (kind = ? AND id > ?)}).
 */
@Repository
public class AttentionQueryRepository {

    /** One item: its kind, the id of the issue, spec, or task and its project. */
    public record Item(AttentionKind kind, String id, String projectId) {
    }

    /** Position after the last row of a page. */
    public record Position(AttentionKind kind, String id) {
    }

    /** Bounded count for one attention kind without hydrating full result rows. */
    public record BoundedCount(int count, boolean atLeast) {
    }

    private static final Comparator<Item> ITEM_ORDER = Comparator
            .comparing((Item item) -> item.kind().name())
            .thenComparingInt((Item item) -> item.id().length())
            .thenComparing(Item::id);

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public AttentionQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    public KeysetPage<Item> page(@Nullable ProjectId project, @Nullable AttentionKind kind, MaxRows maxRows,
            @Nullable Position after) {
        return page(project, kind, null, maxRows, after);
    }

    public KeysetPage<Item> page(@Nullable ProjectId project, @Nullable AttentionKind kind,
            @Nullable String milestoneId, MaxRows maxRows, @Nullable Position after) {
        return page(project, kind, milestoneId, maxRows, after, null);
    }

    public KeysetPage<Item> page(@Nullable ProjectId project, @Nullable AttentionKind kind,
            @Nullable String milestoneId, MaxRows maxRows, @Nullable Position after,
            @Nullable Set<ProjectId> allowedProjects) {
        boolean hasProject = project != null;
        boolean hasMilestone = milestoneId != null;
        if (hasMilestone && !hasProject) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (allowedProjects != null
                && (allowedProjects.isEmpty() || (hasProject && !allowedProjects.contains(project)))) {
            return new KeysetPage<>(List.of(), false);
        }
        ProjectScope scope = hasProject ? ProjectScope.SINGLE
                : (allowedProjects != null ? ProjectScope.IN_SET : ProjectScope.ALL);
        if (kind != null) {
            boolean bindAfterId = false;
            if (after != null) {
                int cmp = kind.name().compareTo(after.kind().name());
                if (cmp < 0) {
                    return new KeysetPage<>(List.of(), false);
                }
                bindAfterId = (cmp == 0);
            }
            String limitedSql = sqlBuilder.applyLimit(
                    AttentionSql.branch(kind, scope, hasMilestone, bindAfterId) + " ORDER BY LENGTH(id), id", ":row_count");
            return runPage(limitedSql, project, milestoneId, allowedProjects, 1, maxRows, after, bindAfterId);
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
                    branches.add(AttentionSql.branch(candidate, scope, hasMilestone, true));
                    bindAfterId = true;
                    continue;
                }
            }
            branches.add(AttentionSql.branch(candidate, scope, hasMilestone, false));
        }
        if (branches.isEmpty()) {
            return new KeysetPage<>(List.of(), false);
        }
        String limitedSql = sqlBuilder.applyLimit(
                "SELECT kind, id, project_id FROM (" + String.join(" UNION ALL ", branches) + ") a ORDER BY kind, LENGTH(id), id",
                ":row_count");
        return runPage(limitedSql, project, milestoneId, allowedProjects, branches.size(), maxRows, after, bindAfterId);
    }

    private KeysetPage<Item> runPage(String limitedSql, @Nullable ProjectId project, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects, int occurrences, MaxRows maxRows, @Nullable Position after,
            boolean bindAfterId) {
        int limit = maxRows.value() + 1;
        if (project == null && allowedProjects != null) {
            List<String> allowedIds = allowedProjects.stream().map(ProjectId::value).sorted().toList();
            List<List<String>> chunks = InLists.chunks(allowedIds, Math.max(1, occurrences));
            if (chunks.size() == 1) {
                return KeysetPage.of(fetchPage(limitedSql, limit, null, milestoneId, chunks.getFirst(), after, bindAfterId),
                        maxRows.value());
            }
            List<Item> merged = new ArrayList<>();
            for (List<String> chunk : chunks) {
                merged.addAll(fetchPage(limitedSql, limit, null, milestoneId, chunk, after, bindAfterId));
            }
            merged.sort(ITEM_ORDER);
            return KeysetPage.of(merged.size() > limit ? merged.subList(0, limit) : merged, maxRows.value());
        }
        return KeysetPage.of(fetchPage(limitedSql, limit, project, milestoneId, null, after, bindAfterId), maxRows.value());
    }

    private List<Item> fetchPage(String limitedSql, int limit, @Nullable ProjectId project,
            @Nullable String milestoneId, @Nullable List<String> allowedChunk, @Nullable Position after,
            boolean bindAfterId) {
        JdbcClient.StatementSpec spec = jdbc.sql(limitedSql).param("row_count", limit);
        spec = bindScope(spec, project, milestoneId, allowedChunk);
        if (bindAfterId) {
            String afterId = Objects.requireNonNull(after, "after").id();
            spec = spec.param("afterId", afterId).param("afterLength", afterId.length());
        }
        return spec.query((rs, _) -> new Item(AttentionKind.valueOf(rs.getString("kind")),
                rs.getString("id"), rs.getString("project_id"))).list();
    }

    /**
     * Counts each attention kind up to {@code cap} without hydrating rows or building cursors.
     */
    public Map<AttentionKind, BoundedCount> counts(@Nullable ProjectId project, int cap) {
        return counts(project, cap, EnumSet.allOf(AttentionKind.class), null, null);
    }

    /** Counts only the requested {@code kinds} up to {@code cap} without hydrating rows or building cursors. */
    public Map<AttentionKind, BoundedCount> counts(@Nullable ProjectId project, int cap,
            @Nullable Set<AttentionKind> kinds) {
        return counts(project, cap, kinds, null, null);
    }

    /** Counts only the requested {@code kinds} up to {@code cap}, optionally filtered by milestone. */
    public Map<AttentionKind, BoundedCount> counts(@Nullable ProjectId project, int cap,
            @Nullable Set<AttentionKind> kinds, @Nullable String milestoneId) {
        return counts(project, cap, kinds, milestoneId, null);
    }

    /** Counts only the requested {@code kinds} up to {@code cap}, optionally narrowed to {@code allowedProjects}. */
    public Map<AttentionKind, BoundedCount> counts(@Nullable ProjectId project, int cap,
            @Nullable Set<AttentionKind> kinds, @Nullable String milestoneId,
            @Nullable Set<ProjectId> allowedProjects) {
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
        if (allowedProjects != null
                && (allowedProjects.isEmpty() || (hasProject && !allowedProjects.contains(project)))) {
            for (AttentionKind kind : AttentionKind.values()) {
                if (kinds.contains(kind)) {
                    result.put(kind, new BoundedCount(0, false));
                }
            }
            return result;
        }
        ProjectScope scope = hasProject ? ProjectScope.SINGLE
                : (allowedProjects != null ? ProjectScope.IN_SET : ProjectScope.ALL);
        List<List<String>> chunks = scope == ProjectScope.IN_SET
                ? InLists.chunks(Objects.requireNonNull(allowedProjects).stream().map(ProjectId::value).sorted().toList())
                : List.of();
        for (AttentionKind kind : AttentionKind.values()) {
            if (!kinds.contains(kind)) {
                continue;
            }
            String sql = AttentionSql.countLimited(sqlBuilder, kind, scope, hasMilestone);
            long fetched = 0;
            if (scope == ProjectScope.IN_SET) {
                // the set scope has no project, and a milestone filter needs one (refused above): no milestone to bind
                for (List<String> chunk : chunks) {
                    fetched += bindScope(jdbc.sql(sql).param("row_count", cap + 1L), null, null, chunk)
                            .query(Long.class).single();
                    if (fetched > cap) {
                        break;
                    }
                }
            } else {
                fetched = bindScope(jdbc.sql(sql).param("row_count", cap + 1L), project, milestoneId, null)
                        .query(Long.class).single();
            }
            boolean truncated = fetched > cap;
            result.put(kind, new BoundedCount((int) Math.min(fetched, cap), truncated));
        }
        return result;
    }

    private static JdbcClient.StatementSpec bindScope(JdbcClient.StatementSpec spec, @Nullable ProjectId project,
            @Nullable String milestoneId, @Nullable List<String> allowedChunk) {
        if (project != null) {
            spec = spec.param("project", project.value());
        } else if (allowedChunk != null) {
            spec = spec.param("allowedProjects", allowedChunk);
        }
        if (milestoneId != null) {
            spec = spec.param("milestoneId", milestoneId);
        }
        return spec;
    }
}
