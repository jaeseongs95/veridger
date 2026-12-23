// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/**
 * What the ledger recorded about the creation of its milestones, for the numbering of milestones that an upgrade gave a
 * temporary sort order. It only reads: the receipts of the batch writes (the answer of a milestone operation names the
 * milestone id and whether it created it), the history rows that name a milestone, the criteria of a project, and the history
 * rows of the milestones themselves (written from 15.0.0 on).
 */
@Repository
public class MilestoneEvidenceRepository {

    /** The stored answer of a batch write that names a milestone id, and when it was reserved; author and key name the row. */
    public record Receipt(String authorId, String operationKey, String response, Instant createdAt) {
    }

    /** A history row (by its id) of an issue, specification, task or criterion that names a milestone in its changes. */
    public record Mention(long id, String entity, String entityId, String op, String changes, Instant occurredAt) {
    }

    private final JdbcClient jdbc;

    public MilestoneEvidenceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The stored answers of the batches that name a milestone id (the caller reads which milestone each created). */
    public List<Receipt> milestoneReceipts() {
        return jdbc.sql("SELECT author_id, operation_key, response, created_at FROM request_receipt "
                + "WHERE operation = 'BATCH' AND response LIKE '%\"milestone_id\"%'")
                .query((rs, _) -> new Receipt(rs.getString("author_id"), rs.getString("operation_key"),
                        rs.getString("response"), Objects.requireNonNull(UtcTime.read(rs, "created_at")))).list();
    }

    /** The creation and link rows of the items and criteria of {@code project} whose changes name a milestone. */
    public List<Mention> mentions(String project) {
        return jdbc.sql("""
                SELECT id, entity, entity_id, op, changes, occurred_at FROM history
                WHERE project_id = :project AND entity IN (:entities)
                  AND op IN (:operations) AND changes LIKE '%"milestone"%'
                """).param("project", project)
                .param("entities", List.of(HistoryEntity.ISSUE.name(), HistoryEntity.SPEC.name(), HistoryEntity.TASK.name(),
                        HistoryEntity.CRITERION.name()))
                .param("operations", List.of(HistoryOp.CREATE.name(), HistoryOp.LINK.name()))
                .query((rs, _) -> new Mention(rs.getLong("id"), rs.getString("entity"), rs.getString("entity_id"),
                        rs.getString("op"), rs.getString("changes"),
                        Objects.requireNonNull(UtcTime.read(rs, "occurred_at")))).list();
    }

    /** The earliest creation row of each milestone of {@code project} in the history (milestone id to its time). */
    public Map<String, Instant> creations(String project) {
        Map<String, Instant> out = new HashMap<>();
        jdbc.sql("""
                SELECT entity_id, MIN(occurred_at) AS created_at FROM history
                WHERE project_id = :project AND entity = :entity AND op = :operation
                GROUP BY entity_id
                """).param("project", project).param("entity", HistoryEntity.MILESTONE.name())
                .param("operation", HistoryOp.CREATE.name())
                .query(rs -> {
                    out.put(rs.getString("entity_id"), Objects.requireNonNull(UtcTime.read(rs, "created_at")));
                });
        return out;
    }

    /** The milestone of each criterion of {@code project} (criterion id to milestone id). */
    public Map<String, String> criterionMilestones(String project) {
        Map<String, String> out = new HashMap<>();
        jdbc.sql("SELECT id, milestone_id FROM milestone_criterion WHERE project_id = :project")
                .param("project", project)
                .query(rs -> {
                    out.put(rs.getString("id"), rs.getString("milestone_id"));
                });
        return out;
    }
}
