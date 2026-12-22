// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Finds defects, specifications, tasks, conditions and decision records by id text. The ids are bound in the
 * chunks of {@link InLists}; the five-branch {@code UNION ALL} query binds them {@value #FIND_ANY_BINDINGS} times.
 * The database compares the ids exactly: the migrator refuses a column of a nondeterministic collation, so no row it answers
 * is checked again here.
 */
@Repository
public class EntityLookupRepository {

    /** How many times the {@code UNION ALL} lookup binds its id list: once per table it reads. */
    private static final int FIND_ANY_BINDINGS = 5;

    /** The columns every kind has in common; {@code mergedInto} is only set for a merged defect. */
    public record Found(String id, @Nullable String projectId, String state, long version,
            @Nullable String mergedInto) {
    }

    /** A row matched across any of the five primary entity tables in a single round-trip. */
    public record TypedFound(HistoryEntity entity, Found row) {
    }

    private final JdbcClient jdbc;

    public EntityLookupRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Exact case-sensitive lookup across issues, specifications, tasks, milestone criteria and architecture decision records
     * in chunked SQL queries.
     */
    private static final String FIND_ANY = "SELECT 'ISSUE' AS entity, id, project_id, status AS state, version, merged_into "
            + "FROM issue WHERE id IN (:ids) "
            + "UNION ALL "
            + "SELECT 'SPEC' AS entity, id, project_id, status AS state, version, CAST(NULL AS VARCHAR(120)) AS merged_into "
            + "FROM spec WHERE id IN (:ids) "
            + "UNION ALL "
            + "SELECT 'TASK' AS entity, id, project_id, state, version, CAST(NULL AS VARCHAR(120)) AS merged_into "
            + "FROM task WHERE id IN (:ids) "
            + "UNION ALL "
            + "SELECT 'CRITERION' AS entity, id, project_id, state, version, CAST(NULL AS VARCHAR(120)) AS merged_into "
            + "FROM milestone_criterion WHERE id IN (:ids) "
            + "UNION ALL "
            + "SELECT 'ADR' AS entity, id, project_id, status AS state, version, CAST(NULL AS VARCHAR(120)) AS merged_into "
            + "FROM adr WHERE id IN (:ids)";

    public List<TypedFound> findAny(@Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<TypedFound> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids, FIND_ANY_BINDINGS)) {
            out.addAll(jdbc.sql(FIND_ANY)
                    .param("ids", chunk)
                    .query((rs, _) -> new TypedFound(HistoryEntity.valueOf(rs.getString("entity")),
                            new Found(rs.getString("id"), rs.getString("project_id"), rs.getString("state"),
                                    rs.getLong("version"), rs.getString("merged_into"))))
                    .list());
        }
        return out;
    }

    /** Exact case-sensitive lookup of tasks with owner actor id and project id, used by detail views without N+1 queries. */
    public record TaskSummaryRow(String id, String state, @Nullable String ownerActorId, @Nullable String projectId) {
        public TaskSummaryRow(String id, String state, @Nullable String ownerActorId) {
            this(id, state, ownerActorId, null);
        }
    }

    /** Batched display metadata for hydrating attention rows on the admin overview without N+1 queries. */
    public record AttentionDetailRow(HistoryEntity entity, String id, String title, @Nullable String ownerActorId,
            @Nullable Instant updatedAt) {
    }

    /** Batched display metadata (title, current state, and project id) for hydrating verification targets without N+1 queries. */
    public record TargetSummaryRow(HistoryEntity entity, String id, String title, String state,
            @Nullable String projectId) {
        public TargetSummaryRow(HistoryEntity entity, String id, String title, String state) {
            this(entity, id, title, state, null);
        }
    }

    public List<TargetSummaryRow> targetSummaries(@Nullable Collection<String> issueIds,
            @Nullable Collection<String> specIds, @Nullable Collection<String> taskIds) {
        List<TargetSummaryRow> out = new ArrayList<>();
        if (issueIds != null && !issueIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(issueIds)) {
                out.addAll(jdbc.sql("SELECT id, title, status, project_id FROM issue WHERE id IN (:ids)")
                        .param("ids", chunk)
                        .query((rs, _) -> new TargetSummaryRow(HistoryEntity.ISSUE, rs.getString("id"),
                                rs.getString("title"), rs.getString("status"), rs.getString("project_id")))
                        .list());
            }
        }
        if (specIds != null && !specIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(specIds)) {
                out.addAll(jdbc.sql("SELECT id, title, status, project_id FROM spec WHERE id IN (:ids)")
                        .param("ids", chunk)
                        .query((rs, _) -> new TargetSummaryRow(HistoryEntity.SPEC, rs.getString("id"),
                                rs.getString("title"), rs.getString("status"), rs.getString("project_id")))
                        .list());
            }
        }
        if (taskIds != null && !taskIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(taskIds)) {
                out.addAll(jdbc.sql("SELECT id, title, state, project_id FROM task WHERE id IN (:ids)")
                        .param("ids", chunk)
                        .query((rs, _) -> new TargetSummaryRow(HistoryEntity.TASK, rs.getString("id"),
                                rs.getString("title"), rs.getString("state"), rs.getString("project_id")))
                        .list());
            }
        }
        return out;
    }

    private static final String ISSUE_EFFECTIVE_OWNER = "COALESCE(owner_actor_id, "
            + "(SELECT d.recorded_by FROM deliverable d WHERE d.id = "
            + "(SELECT MAX(d2.id) FROM deliverable d2 WHERE d2.target_entity = :target AND d2.target_id = issue.id)))";

    public List<AttentionDetailRow> attentionDetails(@Nullable Collection<String> issueIds,
            @Nullable Collection<String> specIds, @Nullable Collection<String> taskIds) {
        return attentionDetails(issueIds, specIds, taskIds, List.of());
    }

    public List<AttentionDetailRow> attentionDetails(@Nullable Collection<String> issueIds,
            @Nullable Collection<String> specIds, @Nullable Collection<String> taskIds,
            @Nullable Collection<String> criterionIds) {
        List<AttentionDetailRow> out = new ArrayList<>();
        if (issueIds != null && !issueIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(issueIds)) {
                out.addAll(jdbc.sql("SELECT id, title, " + ISSUE_EFFECTIVE_OWNER + " AS effective_owner, updated_at "
                        + "FROM issue WHERE id IN (:ids)")
                        .param("ids", chunk).param("target", DeliverableTarget.ISSUE.name())
                        .query((rs, _) -> new AttentionDetailRow(HistoryEntity.ISSUE, rs.getString("id"),
                                rs.getString("title"), rs.getString("effective_owner"),
                                Objects.requireNonNull(UtcTime.read(rs, "updated_at"))))
                        .list());
            }
        }
        if (specIds != null && !specIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(specIds)) {
                out.addAll(jdbc.sql("SELECT id, title, owner_actor_id, updated_at FROM spec WHERE id IN (:ids)")
                        .param("ids", chunk)
                        .query((rs, _) -> new AttentionDetailRow(HistoryEntity.SPEC, rs.getString("id"),
                                rs.getString("title"), rs.getString("owner_actor_id"),
                                Objects.requireNonNull(UtcTime.read(rs, "updated_at"))))
                        .list());
            }
        }
        if (taskIds != null && !taskIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(taskIds)) {
                out.addAll(jdbc.sql("SELECT id, title, owner_actor_id, updated_at FROM task WHERE id IN (:ids)")
                        .param("ids", chunk)
                        .query((rs, _) -> new AttentionDetailRow(HistoryEntity.TASK, rs.getString("id"),
                                rs.getString("title"), rs.getString("owner_actor_id"),
                                Objects.requireNonNull(UtcTime.read(rs, "updated_at"))))
                        .list());
            }
        }
        if (criterionIds != null && !criterionIds.isEmpty()) {
            for (List<String> chunk : InLists.chunks(criterionIds)) {
                out.addAll(jdbc.sql("SELECT id, code, criterion_text, created_by FROM milestone_criterion WHERE id IN (:ids)")
                        .param("ids", chunk)
                        .query((rs, _) -> {
                            String code = rs.getString("code");
                            String text = rs.getString("criterion_text");
                            String safeText = text == null ? "" : text;
                            String title = (code != null && !code.isBlank()) ? code + ": " + safeText : safeText;
                            return new AttentionDetailRow(HistoryEntity.CRITERION, rs.getString("id"), title,
                                    rs.getString("created_by"), null);
                        })
                        .list());
            }
        }
        return out;
    }

    public List<TaskSummaryRow> taskSummaries(@Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<TaskSummaryRow> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            out.addAll(jdbc.sql("SELECT id, state, owner_actor_id, project_id FROM task WHERE id IN (:ids) ORDER BY id")
                    .param("ids", chunk)
                    .query((rs, _) -> new TaskSummaryRow(rs.getString("id"), rs.getString("state"),
                            rs.getString("owner_actor_id"), rs.getString("project_id")))
                    .list());
        }
        out.sort(Comparator.comparing(TaskSummaryRow::id));
        return out;
    }

    /** Exact case-sensitive lookup of issues by id. */
    public List<Found> issues(@Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Found> fetched = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            fetched.addAll(jdbc.sql("SELECT id, project_id, status, version, merged_into FROM issue WHERE id IN (:ids) "
                    + "ORDER BY id").param("ids", chunk)
                    .query((rs, _) -> new Found(rs.getString("id"), rs.getString("project_id"), rs.getString("status"),
                            rs.getLong("version"), rs.getString("merged_into")))
                    .list());
        }
        return sortedById(fetched);
    }

    /** Exact case-sensitive lookup of specifications by id. */
    public List<Found> specs(@Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Found> fetched = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            fetched.addAll(jdbc.sql("SELECT id, project_id, status, version FROM spec WHERE id IN (:ids) ORDER BY id")
                    .param("ids", chunk)
                    .query((rs, _) -> new Found(rs.getString("id"), rs.getString("project_id"), rs.getString("status"),
                            rs.getLong("version"), null))
                    .list());
        }
        return sortedById(fetched);
    }

    /** Exact case-sensitive lookup of tasks by id. */
    public List<Found> tasks(@Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Found> fetched = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            fetched.addAll(jdbc.sql("SELECT id, project_id, state, version FROM task WHERE id IN (:ids) ORDER BY id")
                    .param("ids", chunk)
                    .query((rs, _) -> new Found(rs.getString("id"), rs.getString("project_id"), rs.getString("state"),
                            rs.getLong("version"), null))
                    .list());
        }
        return sortedById(fetched);
    }

    /** Exact case-sensitive lookup of milestone criteria by id. */
    public List<Found> criteria(@Nullable Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Found> fetched = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            fetched.addAll(jdbc.sql("SELECT id, project_id, state, version FROM milestone_criterion WHERE id IN (:ids) "
                    + "ORDER BY id").param("ids", chunk)
                    .query((rs, _) -> new Found(rs.getString("id"), rs.getString("project_id"), rs.getString("state"),
                            rs.getLong("version"), null))
                    .list());
        }
        return sortedById(fetched);
    }

    /** The rows of every chunk in one order of ids (each chunk comes back in its own order). */
    private static List<Found> sortedById(List<Found> fetched) {
        fetched.sort(Comparator.comparing(Found::id));
        return fetched;
    }
}
