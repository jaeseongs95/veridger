// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The waivers of single test cases: asked by an author for a case of the plan of a milestone, decided by a reviewer, taken back
 * by the author, or ended when the plan moves on without the case. A waiver changes state with its version as the guard. Like every
 * repository it joins the transaction of its caller and opens none; the callers hold the row of the project.
 */
@Repository
public class TestWaiverRepository {

    /** One waiver. */
    public record Waiver(String id, String projectId, String milestoneId, String caseId, String planRevId,
            TestWaiverKind kind, String reason, TestWaiverState state, String requestedBy, Instant requestedAt,
            String decidedBy, Instant decidedAt, String decideReason, long version) {
    }

    private static final String COLUMNS = "id, project_id, milestone_id, case_id, plan_rev_id, waiver_kind, reason, state, "
            + "requested_by, requested_at, decided_by, decided_at, decide_reason, version";

    private final JdbcClient jdbc;

    public TestWaiverRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Waiver> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_case_waiver WHERE id = :id").param("id", id)
                .query(TestWaiverRepository::row).optional();
    }

    /** The waivers of a milestone in one of {@code states}, in the order of the case and then of the request. */
    public List<Waiver> ofMilestone(String project, String milestone, Collection<TestWaiverState> states) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_case_waiver WHERE project_id = :project AND milestone_id = :milestone "
                + "AND state IN (:states) ORDER BY case_id, requested_at, id")
                .param("project", project).param("milestone", milestone)
                .param("states", states.stream().map(Enum::name).toList()).query(TestWaiverRepository::row).list();
    }

    /** The waiver of a case of a milestone that is asked or approved, if any (there is at most one). */
    public Optional<Waiver> standing(String project, String milestone, String caseId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_case_waiver WHERE project_id = :project AND milestone_id = :milestone "
                + "AND case_id = :case AND state IN ('REQUESTED', 'APPROVED')")
                .param("project", project).param("milestone", milestone).param("case", caseId)
                .query(TestWaiverRepository::row).list().stream().findFirst();
    }

    public void insert(Waiver w) {
        jdbc.sql("INSERT INTO test_case_waiver (" + COLUMNS + ") VALUES (:id, :project, :milestone, :case, :rev, :kind, "
                + ":reason, :state, :by, :at, NULL, NULL, NULL, 0)")
                .param("id", w.id()).param("project", w.projectId()).param("milestone", w.milestoneId())
                .param("case", w.caseId()).param("rev", w.planRevId()).param("kind", w.kind().name())
                .param("reason", w.reason()).param("state", TestWaiverState.REQUESTED.name()).param("by", w.requestedBy())
                .param("at", UtcTime.toDb(w.requestedAt())).update();
    }

    /**
     * Moves a waiver to {@code to}, decided by {@code by} at {@code at} with {@code reason}, if it still has the version
     * {@code version}; whether it moved.
     */
    public boolean decide(String id, long version, TestWaiverState to, String by, Instant at, String reason) {
        return jdbc.sql("UPDATE test_case_waiver SET state = :to, decided_by = :by, decided_at = :at, decide_reason = :reason, "
                + "version = version + 1 WHERE id = :id AND version = :version")
                .param("to", to.name()).param("by", by).param("at", UtcTime.toDb(at)).param("reason", reason)
                .param("id", id).param("version", version).update() == 1;
    }

    private static Waiver row(ResultSet rs, int n) throws SQLException {
        return new Waiver(rs.getString("id"), rs.getString("project_id"), rs.getString("milestone_id"),
                rs.getString("case_id"), rs.getString("plan_rev_id"), TestWaiverKind.valueOf(rs.getString("waiver_kind")),
                rs.getString("reason"), TestWaiverState.valueOf(rs.getString("state")), rs.getString("requested_by"),
                UtcTime.read(rs, "requested_at"), rs.getString("decided_by"), UtcTime.read(rs, "decided_at"),
                rs.getString("decide_reason"), rs.getLong("version"));
    }
}
