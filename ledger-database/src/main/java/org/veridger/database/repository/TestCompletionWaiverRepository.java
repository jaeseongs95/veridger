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
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.validation.HasVisibleText;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/**
 * The waivers of the test gate: an issue resolved or a task completed with {@code tests_waived_reason} while cases of its scope
 * were not met. A row is keyed by the history row of the completion and written once. Like every repository it joins the
 * transaction of its caller and opens none.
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

    /** The waivers of one issue or task, the latest first. */
    public List<Waiver> ofTarget(DeliverableTarget entity, String targetId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_completion_waiver WHERE target_entity = :entity "
                + "AND target_id = :target ORDER BY history_id DESC")
                .param("entity", entity.name()).param("target", targetId).query((rs, _) -> row(rs)).list();
    }

    /** The latest waiver of each of the issues or tasks, by id; one without a waiver is left out. */
    public Map<String, Waiver> latestOf(DeliverableTarget entity, Collection<String> targetIds) {
        Map<String, Waiver> out = new HashMap<>();
        InLists.read(List.copyOf(targetIds), chunk -> jdbc.sql("SELECT " + COLUMNS + " FROM test_completion_waiver "
                + "WHERE target_entity = :entity AND target_id IN (:ids) ORDER BY history_id")
                .param("entity", entity.name()).param("ids", chunk).query((rs, _) -> row(rs)).list())
                .forEach(w -> out.put(w.targetId(), w));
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
