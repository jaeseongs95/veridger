// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * The waivers of single test cases: asked by an author for a case of the plan of a milestone, decided by a reviewer, taken back
 * by the author, or ended when the plan moves on without the case. A waiver changes state with its version as the guard. Like every
 * repository it joins the transaction of its caller and opens none; the callers hold the row of the project.
 */
@Repository
@Validated
public class TestWaiverRepository {

    /** One waiver. */
    public record Waiver(String id, String projectId, String milestoneId, String caseId,
            TestWaiverKind kind, String reason, TestWaiverState state, String requestedBy, Instant requestedAt,
            @Nullable String decidedBy, @Nullable Instant decidedAt, @Nullable String decideReason, long version) {
    }

    private static final String COLUMNS = "id, project_id, milestone_id, case_id, waiver_kind, reason, state, "
            + "requested_by, requested_at, decided_by, decided_at, decide_reason, version";

    /** The states of a waiver that stands: asked, or approved. */
    private static final List<String> STANDING = List.of(TestWaiverState.REQUESTED.name(), TestWaiverState.APPROVED.name());

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public TestWaiverRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public Optional<Waiver> find(@Nullable String id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_case_waiver WHERE id = :id").param("id", id)
                .query((rs, _) -> row(rs)).optional();
    }

    /** The waivers of a milestone in one of {@code states}, in the order of the case and then of the request. */
    public List<Waiver> ofMilestone(String project, String milestone, Collection<TestWaiverState> states) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_case_waiver WHERE project_id = :project AND milestone_id = :milestone "
                + "AND state IN (:states) ORDER BY case_id, requested_at, id")
                .param("project", project).param("milestone", milestone)
                .param("states", states.stream().map(Enum::name).toList()).query((rs, _) -> row(rs)).list();
    }

    /**
     * Keyset page of waivers of a project (optionally filtered by milestone and state), newest requested first
     * ({@code requested_at DESC, id DESC}), before {@code (beforeAt, beforeId)} when non-null, at most {@code limit}.
     */
    public List<Waiver> waiverPage(String project, @Nullable String milestone, @Nullable TestWaiverState state,
            @Nullable Instant beforeAt, @Nullable String beforeId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM test_case_waiver WHERE project_id = :project");
        if (milestone != null) {
            sql.append(" AND milestone_id = :milestone");
        }
        if (state != null) {
            sql.append(" AND state = :state");
        }
        if (beforeAt != null && beforeId != null) {
            sql.append(" AND (requested_at < :beforeAt OR (requested_at = :beforeAt AND id < :beforeId))");
        }
        sql.append(" ORDER BY requested_at DESC, id DESC");
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count")).param("project", project)
                .param("row_count", limit);
        if (milestone != null) {
            spec = spec.param("milestone", milestone);
        }
        if (state != null) {
            spec = spec.param("state", state.name());
        }
        if (beforeAt != null && beforeId != null) {
            spec = spec.param("beforeAt", UtcTime.toDb(beforeAt)).param("beforeId", beforeId);
        }
        return spec.query((rs, _) -> row(rs)).list();
    }

    /** Waivers of one case in a project, newest requested first, at most {@code limit}. */
    public List<Waiver> ofCase(String project, String caseId, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + COLUMNS + " FROM test_case_waiver "
                + "WHERE project_id = :project AND case_id = :case ORDER BY requested_at DESC, id DESC", ":row_count"))
                .param("project", project).param("case", caseId).param("row_count", limit)
                .query((rs, _) -> row(rs)).list();
    }

    /** Case ids among {@code caseIds} that have an APPROVED waiver on the milestone. */
    public Set<String> approvedCasesAmong(String project, String milestone, Collection<String> caseIds) {
        Set<String> out = new HashSet<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            out.addAll(jdbc.sql("SELECT case_id FROM test_case_waiver WHERE project_id = :project "
                    + "AND milestone_id = :milestone AND state = :approved AND case_id IN (:ids)")
                    .param("project", project).param("milestone", milestone).param("ids", chunk)
                    .param("approved", TestWaiverState.APPROVED.name())
                    .query((rs, _) -> rs.getString(1)).list());
        }
        return out;
    }

    /** The waiver of a case of a milestone that is asked or approved, if any (there is at most one). */
    public Optional<Waiver> standing(String project, String milestone, String caseId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_case_waiver WHERE project_id = :project AND milestone_id = :milestone "
                + "AND case_id = :case AND state IN (:standing)")
                .param("project", project).param("milestone", milestone).param("case", caseId)
                .param("standing", STANDING)
                .query((rs, _) -> row(rs)).list().stream().findFirst();
    }

    /** The decision about a waiver: every state but REQUESTED, which nobody has decided. */
    public record Decision(TestWaiverState to, String by, Instant at, String reason) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when(to == TestWaiverState.REQUESTED, "state", ValidationReason.EXISTS_ONLY_FOR, "a waiver without a decision")
                    .list();
        }
    }

    public void insert(Waiver w) {
        jdbc.sql("INSERT INTO test_case_waiver (" + COLUMNS + ") VALUES (:id, :project, :milestone, :case, :kind, "
                + ":reason, :state, :by, :at, NULL, NULL, NULL, 0)")
                .param("id", w.id()).param("project", w.projectId()).param("milestone", w.milestoneId())
                .param("case", w.caseId()).param("kind", w.kind().name())
                .param("reason", w.reason()).param("state", TestWaiverState.REQUESTED.name()).param("by", w.requestedBy())
                .param("at", UtcTime.toDb(w.requestedAt())).update();
    }

    /** Decides a waiver if it still has the version {@code version}; whether it did. */
    public boolean decide(String id, long version, @Valid Decision decision) {
        return jdbc.sql("UPDATE test_case_waiver SET state = :to, decided_by = :by, decided_at = :at, decide_reason = :reason, "
                + "version = version + 1 WHERE id = :id AND version = :version")
                .param("to", decision.to().name()).param("by", decision.by()).param("at", UtcTime.toDb(decision.at()))
                .param("reason", decision.reason()).param("id", id).param("version", version).update() == 1;
    }

    /** Expires standing (REQUESTED or APPROVED) waivers of one case in a milestone. */
    public int expireStandingOfCase(String project, String milestone, String caseId, String by, Instant at,
            String reason) {
        return jdbc.sql("UPDATE test_case_waiver SET state = :expired, decided_by = :by, decided_at = :at, "
                + "decide_reason = :reason, version = version + 1 WHERE project_id = :project "
                + "AND milestone_id = :milestone AND case_id = :case AND state IN (:standing)")
                .param("expired", TestWaiverState.EXPIRED.name()).param("standing", STANDING)
                .param("by", by).param("at", UtcTime.toDb(at)).param("reason", reason)
                .param("project", project).param("milestone", milestone).param("case", caseId).update();
    }

    /** Moves the standing (REQUESTED or APPROVED) waiver of a case in a milestone to another case of the project. */
    public void moveStanding(String project, String milestone, String fromCase, String toCase) {
        jdbc.sql("UPDATE test_case_waiver SET case_id = :to, version = version + 1 WHERE project_id = :project "
                + "AND milestone_id = :milestone AND case_id = :from AND state IN (:standing)")
                .param("to", toCase).param("standing", STANDING).param("project", project)
                .param("milestone", milestone).param("from", fromCase).update();
    }

    /** Expires standing (REQUESTED or APPROVED) waivers of one case across all milestones of a project. */
    public int expireStandingOfCaseInProject(String project, String caseId, String by, Instant at, String reason) {
        return jdbc.sql("UPDATE test_case_waiver SET state = :expired, decided_by = :by, decided_at = :at, "
                + "decide_reason = :reason, version = version + 1 WHERE project_id = :project "
                + "AND case_id = :case AND state IN (:standing)")
                .param("expired", TestWaiverState.EXPIRED.name()).param("standing", STANDING)
                .param("by", by).param("at", UtcTime.toDb(at)).param("reason", reason)
                .param("project", project).param("case", caseId).update();
    }

    private static Waiver row(ResultSet rs) throws SQLException {
        return new Waiver(rs.getString("id"), rs.getString("project_id"), rs.getString("milestone_id"),
                rs.getString("case_id"), TestWaiverKind.valueOf(rs.getString("waiver_kind")),
                rs.getString("reason"), TestWaiverState.valueOf(rs.getString("state")), rs.getString("requested_by"),
                Objects.requireNonNull(UtcTime.read(rs, "requested_at")), rs.getString("decided_by"),
                UtcTime.read(rs, "decided_at"),
                rs.getString("decide_reason"), rs.getLong("version"));
    }
}
