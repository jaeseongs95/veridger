// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The waivers of the test gate: an issue resolved or a task completed with {@code tests_waived_reason} while cases of its scope
 * were not met. A row is keyed by the history row of the completion and written once. Like every repository it joins the
 * transaction of its caller and opens none.
 */
@Repository
public class TestCompletionWaiverRepository {

    /**
     * One waiver: the completion it belongs to, the revision of the plan and the counts it was decided on (the milestone and the
     * revision are null when the scope had no plan to count against), the reason and who gave it.
     */
    public record Waiver(long historyId, String projectId, DeliverableTarget targetEntity, String targetId, String toState,
            String milestoneId, String planRevId, int members, int notRun, int failed, int errored, int skipped,
            int unstable, String reason, String waivedBy, Instant waivedAt) {

        /** How many cases of the scope were not met. */
        public int unmet() {
            return notRun + failed + errored + skipped + unstable;
        }
    }

    private static final String COLUMNS = "history_id, project_id, target_entity, target_id, to_state, milestone_id, "
            + "plan_rev_id, member_count, not_run_count, fail_count, error_count, skip_count, unstable_count, reason, "
            + "waived_by, waived_at";

    private final JdbcClient jdbc;

    public TestCompletionWaiverRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Writes the waiver of a completion. */
    public void insert(Waiver w) {
        jdbc.sql("INSERT INTO test_completion_waiver (" + COLUMNS + ") VALUES (:history, :project, :entity, :target, "
                + ":state, :milestone, :rev, :members, :notRun, :failed, :errored, :skipped, :unstable, :reason, :by, :at)")
                .param("history", w.historyId()).param("project", w.projectId()).param("entity", w.targetEntity().name())
                .param("target", w.targetId()).param("state", w.toState()).param("milestone", w.milestoneId())
                .param("rev", w.planRevId()).param("members", w.members()).param("notRun", w.notRun())
                .param("failed", w.failed()).param("errored", w.errored()).param("skipped", w.skipped())
                .param("unstable", w.unstable()).param("reason", w.reason()).param("by", w.waivedBy())
                .param("at", UtcTime.toDb(w.waivedAt())).update();
    }

    /** The waivers of one issue or task, the latest first. */
    public List<Waiver> ofTarget(DeliverableTarget entity, String targetId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_completion_waiver WHERE target_entity = :entity "
                + "AND target_id = :target ORDER BY history_id DESC")
                .param("entity", entity.name()).param("target", targetId).query((rs, n) -> row(rs)).list();
    }

    private static Waiver row(ResultSet rs) throws SQLException {
        return new Waiver(rs.getLong("history_id"), rs.getString("project_id"),
                DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("to_state"), rs.getString("milestone_id"), rs.getString("plan_rev_id"),
                rs.getInt("member_count"), rs.getInt("not_run_count"), rs.getInt("fail_count"), rs.getInt("error_count"),
                rs.getInt("skip_count"), rs.getInt("unstable_count"), rs.getString("reason"), rs.getString("waived_by"),
                UtcTime.read(rs, "waived_at"));
    }
}
