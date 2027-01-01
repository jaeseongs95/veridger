// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CompletionStates;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.validation.HasVisibleText;

/**
 * The waivers of the test gate: an issue resolved or a task completed with {@code tests_waived_reason} while cases of its scope
 * were not met. A row is keyed by the history row of the completion and written once, with the milestones that the completion
 * waived ({@code test_waiver_milestone}). Like every repository it joins the transaction of its caller and opens
 * none.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class TestCompletionWaiverRepository {

    /**
     * One waiver: the completion it belongs to, the milestone and the counts it was decided on (the milestone is null
     * when the scope had no milestone to count against), the reason and who gave it.
     */
    public record Waiver(long historyId, String projectId, DeliverableTarget targetEntity, String targetId, String toState,
            @Nullable String milestoneId, @PositiveOrZero int members, @PositiveOrZero int notRun, @PositiveOrZero int failed,
            @PositiveOrZero int errored, @PositiveOrZero int skipped, @PositiveOrZero int unstable,
            @HasVisibleText(multiLine = true) String reason, String waivedBy, Instant waivedAt) {

        /** How many cases of the scope were not met. */
        public int unmet() {
            return notRun + failed + errored + skipped + unstable;
        }
    }

    private static final String COLUMNS = "history_id, project_id, target_entity, target_id, to_state, milestone_id, "
            + "member_count, not_run_count, fail_count, error_count, skip_count, unstable_count, reason, "
            + "waived_by, waived_at";

    private final JdbcClient jdbc;

    /** Writes the waiver of a completion. */
    public void insert(@Valid Waiver w) {
        jdbc.sql("INSERT INTO test_completion_waiver (" + COLUMNS + ") VALUES (:history, :project, :entity, :target, "
                + ":state, :milestone, :members, :notRun, :failed, :errored, :skipped, :unstable, :reason, :by, :at)")
                .param("history", w.historyId()).param("project", w.projectId()).param("entity", w.targetEntity().name())
                .param("target", w.targetId()).param("state", w.toState()).param("milestone", w.milestoneId())
                .param("members", w.members()).param("notRun", w.notRun())
                .param("failed", w.failed()).param("errored", w.errored()).param("skipped", w.skipped())
                .param("unstable", w.unstable()).param("reason", w.reason()).param("by", w.waivedBy())
                .param("at", UtcTime.toDb(w.waivedAt())).update();
    }

    /** Writes the milestones that the completion of {@code historyId} waived, beside its waiver. */
    public void insertMilestones(long historyId, String projectId, Collection<String> milestoneIds) {
        for (String milestoneId : milestoneIds) {
            jdbc.sql("INSERT INTO test_waiver_milestone (history_id, project_id, milestone_id) "
                    + "VALUES (:history, :project, :milestone)")
                    .param("history", historyId).param("project", projectId).param("milestone", milestoneId).update();
        }
    }

    /** The waivers of one issue or task, the latest first. */
    public List<Waiver> ofTarget(DeliverableTarget entity, String targetId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_completion_waiver WHERE target_entity = :entity "
                + "AND target_id = :target ORDER BY history_id DESC")
                .param("entity", entity.name()).param("target", targetId).query((rs, _) -> row(rs)).list();
    }

    /**
     * The waiver of the completion that each of the records stands on and that waived {@code milestoneId}, by id. A waiver
     * belongs to one completion: a verdict on it leaves it standing, but once the record left the reported states after it (a return by
     * a reviewer, or a move of its author) or was completed again, the later completion stands on its own gates, and the waiver
     * no longer tells anything. A record without such a waiver is left out.
     */
    public Map<String, Map<String, Waiver>> latestOf(DeliverableTarget entity, Collection<String> targetIds,
            Collection<String> milestoneIds) {
        Map<String, Map<String, Waiver>> out = new HashMap<>();
        // every pair of a record and a milestone is read by one statement, so the latest row of a pair is the last that it gives
        for (List<String> milestones : InLists.chunks(milestoneIds)) {
            InLists.read(targetIds, chunk -> jdbc.sql("SELECT w.*, wm.milestone_id AS held_in "
                    + "FROM test_completion_waiver w JOIN test_waiver_milestone wm ON wm.history_id = w.history_id "
                    + "WHERE w.target_entity = :entity AND w.target_id IN (:ids) AND wm.milestone_id IN (:milestones) "
                    // no later row left the completion or made it anew; asked this way, the history of each record alone is read
                    + "AND w.history_id >= COALESCE((SELECT MAX(h.id) FROM history h WHERE h.entity = :entity "
                    + "AND h.entity_id = w.target_id AND h.op = :transition AND ((h.from_state IN (:done) "
                    + "AND h.to_state NOT IN (:done)) OR (h.to_state IN (:completions) AND h.from_state NOT IN (:done)))), 0) "
                    + "ORDER BY w.history_id")
                    .param("entity", entity.name()).param("ids", chunk).param("milestones", milestones)
                    .param("transition", HistoryOp.TRANSITION.name()).param("done", CompletionStates.REPORTED)
                    .param("completions", CompletionStates.COMPLETIONS)
                    .query((rs, _) -> Map.entry(rs.getString("held_in"), row(rs))).list())
                    .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new HashMap<>())
                            .put(e.getValue().targetId(), e.getValue()));
        }
        return out;
    }

    private static Waiver row(ResultSet rs) throws SQLException {
        return new Waiver(rs.getLong("history_id"), rs.getString("project_id"),
                DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("to_state"), rs.getString("milestone_id"),
                rs.getInt("member_count"), rs.getInt("not_run_count"), rs.getInt("fail_count"), rs.getInt("error_count"),
                rs.getInt("skip_count"), rs.getInt("unstable_count"), rs.getString("reason"), rs.getString("waived_by"),
                UtcTime.readPresent(rs, "waived_at"));
    }
}
