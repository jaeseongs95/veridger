// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.HistoryEntity;

/**
 * The milestones of the history rows: each milestone that a record was linked to when its row was written, by its id and by the
 * name it had then. The rows are written once, with their history row, and are never changed: a milestone that is renamed or a link
 * that is removed later changes nothing here.
 */
@Repository
public class HistoryMilestoneRepository {

    private static final int BATCH = 1000;

    /** One milestone of a history row; the project and the time are those of the history row. */
    public record Row(long historyId, String milestoneId, String projectId, String milestoneName, Instant occurredAt) {
    }

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;

    public HistoryMilestoneRepository(JdbcClient jdbc, JdbcTemplate batchJdbc) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
    }

    public void insert(List<Row> rows) {
        batchJdbc.batchUpdate("INSERT INTO history_milestone (history_id, milestone_id, project_id, milestone_name, occurred_at) "
                + "VALUES (?, ?, ?, ?, ?)", rows, BATCH, (ps, row) -> {
                    ps.setLong(1, row.historyId());
                    ps.setString(2, row.milestoneId());
                    ps.setString(3, row.projectId());
                    ps.setString(4, row.milestoneName());
                    ps.setObject(5, UtcTime.toDb(row.occurredAt()));
                });
    }

    /**
     * The ids of the milestones that each of {@code ids} is linked to now, by the id of the record; a record without one is left
     * out. Only the kinds that have milestones of their own are accepted.
     */
    public Map<String, Set<String>> linkedNow(String project, HistoryEntity kind, Collection<String> ids) {
        String query = switch (kind) {
            case ISSUE, SPEC, TASK, ADR -> "SELECT item_id, milestone_id FROM milestone_item "
                    + "WHERE project_id = :project AND item_kind = :kind AND item_id IN (:ids)";
            case CRITERION -> "SELECT id, milestone_id FROM milestone_criterion WHERE project_id = :project AND id IN (:ids)";
            case TEST_CASE -> "SELECT case_id, milestone_id FROM test_case_milestone "
                    + "WHERE project_id = :project AND case_id IN (:ids)";
            default -> throw new IllegalArgumentException("no milestones of its own: " + kind);
        };
        Map<String, Set<String>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql(query).param("project", project).param("kind", kind.token()).param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                    .forEach(link -> out.computeIfAbsent(link.getKey(), _ -> new TreeSet<>()).add(link.getValue()));
        }
        return out;
    }
}
