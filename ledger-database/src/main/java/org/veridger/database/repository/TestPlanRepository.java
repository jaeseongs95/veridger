// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPlanChange;
import org.veridger.domain.rule.TestPlanState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The catalog of the test cases of the projects and the revisions of the plans of the milestones: a case is written once when
 * it is first seen and only its state changes after; a revision, its members, its differences and the aliases it records are
 * written once and never changed (the decision of a reviewer on a held revision is a row of its own). The head of the plan of a
 * milestone is the one row here that moves. Like every repository it joins the transaction of its caller and opens none; the
 * callers hold the row of the project, so the writes of one project are made one after the other.
 */
@Repository
public class TestPlanRepository {

    /** One case of the catalog. */
    public record Case(String id, String projectId, long caseNo, String caseKey, String keyHash, String framework,
            String displayName, String sourcePath, String tags, String firstRevId, TestCaseState state, String createdBy,
            Instant createdAt) {
    }

    /** One revision of a plan. */
    public record Revision(String id, String projectId, String milestoneId, long revNo, String parentRevId,
            String manifestSha256, String sourceRef, int members, int added, int removed, int renamed, int disabled,
            TestPlanState state, String heldReason, String createdBy, Instant createdAt) {
    }

    /** The decision of a reviewer on a held revision. */
    public record Decision(String revId, TestPlanState decision, String reason, String decidedBy, Instant decidedAt) {
    }

    /**
     * The head of the plan of a milestone: the revision that counts ({@code null} before the first), the publication sequence
     * at which it became the head, and the sequence of the latest publication (a revision or a run) of the milestone.
     */
    public record Head(String projectId, String milestoneId, String headRevId, long headSeq, long publishSeq,
            long version) {
    }

    /** A member of a revision: the case and whether its source turned it off. */
    public record Member(String caseId, boolean disabled) {
    }

    /** A difference of a revision against the one before it. */
    public record Diff(String caseId, TestPlanChange change) {
    }

    /** A rename that a manifest declared: the old case now answers as the new one. */
    public record Alias(String oldCaseId, String newCaseId) {
    }

    /** A rename with the revision that declared it. */
    public record CaseAlias(String oldCaseId, String newCaseId, String revId) {
    }

    /** A milestone whose current head plan contains a case, and whether the case is disabled there. */
    public record CaseMilestone(String milestoneId, String revId, boolean disabled) {
    }

    /**
     * A candidate unmet case of the head revision of a milestone: not waived and either not run since the head moved,
     * having a non-PASS latest outcome, or a flaky PASS that the caller checks against the unstable window.
     */
    public record UnmetCandidate(String caseId, String caseKey, String displayName, TestOutcome outcome, boolean flaky) {
    }

    private static final String CASE_COLUMNS = "id, project_id, case_no, case_key, key_hash, framework, display_name, "
            + "source_path, case_tags, first_rev_id, state, created_by, created_at";

    private static final String REVISION_COLUMNS = "id, project_id, milestone_id, rev_no, parent_rev_id, manifest_sha256, "
            + "source_ref, member_count, added_count, removed_count, renamed_count, disabled_count, state, held_reason, "
            + "created_by, created_at";

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    public TestPlanRepository(JdbcClient jdbc, JdbcTemplate batchJdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
        this.sqlBuilder = sqlBuilder;
    }

    // ---- catalog

    /** The cases of a project by the hash of their key, for the hashes given (looked up 500 at a time). */
    public Map<String, Case> casesByHash(String project, Collection<String> hashes) {
        Map<String, Case> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(hashes)) {
            jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE project_id = :project AND key_hash IN (:hashes)")
                    .param("project", project).param("hashes", chunk).query(TestPlanRepository::caseRow).list()
                    .forEach(c -> out.put(c.keyHash(), c));
        }
        return out;
    }

    /** The cases by id (looked up 500 at a time). */
    public Map<String, Case> cases(Collection<String> ids) {
        Map<String, Case> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE id IN (:ids)").param("ids", chunk)
                    .query(TestPlanRepository::caseRow).list().forEach(c -> out.put(c.id(), c));
        }
        return out;
    }

    /**
     * The cases of a project in the order of their number, after {@code afterNo} (0 for the first page), at most {@code limit};
     * {@code contains}, when given, keeps the cases whose key holds it, case ignored.
     */
    public List<Case> casePage(String project, String contains, long afterNo, int limit) {
        return casePage(project, contains, null, null, afterNo, limit);
    }

    /**
     * Filtered catalog page in case-number order after {@code afterNo}, at most {@code limit}: {@code contains} matches the
     * normalized key or display name (case ignored), {@code state} filters {@code ACTIVE}/{@code RETIRED}, and
     * {@code framework} filters exact framework name.
     */
    public List<Case> casePage(String project, String contains, TestCaseState state, String framework, long afterNo,
            int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + CASE_COLUMNS + " FROM test_case WHERE project_id = :project "
                + "AND case_no > :after");
        if (contains != null) {
            sql.append(" AND (LOWER(case_key) LIKE LOWER(:contains) ESCAPE '\\' "
                    + "OR (display_name IS NOT NULL AND LOWER(display_name) LIKE LOWER(:contains) ESCAPE '\\'))");
        }
        if (state != null) {
            sql.append(" AND state = :state");
        }
        if (framework != null) {
            sql.append(" AND framework = :framework");
        }
        sql.append(" ORDER BY case_no");
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count")).param("project", project)
                .param("after", afterNo).param("row_count", limit);
        if (contains != null) {
            spec = spec.param("contains", LikePattern.contains(contains));
        }
        if (state != null) {
            spec = spec.param("state", state.token());
        }
        if (framework != null) {
            spec = spec.param("framework", framework);
        }
        return spec.query(TestPlanRepository::caseRow).list();
    }

    /** Distinct non-null framework names present in a project's catalog, in alphabetical order. */
    public List<String> frameworks(String project) {
        return jdbc.sql("SELECT DISTINCT framework FROM test_case WHERE project_id = :project "
                + "AND framework IS NOT NULL ORDER BY framework").param("project", project).query(String.class).list();
    }

    /** One case of a project by id. */
    public Optional<Case> findCase(String project, String id) {
        return jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id).query(TestPlanRepository::caseRow).optional();
    }

    /** One case by its global id. */
    public Optional<Case> findCase(String id) {
        return jdbc.sql("SELECT " + CASE_COLUMNS + " FROM test_case WHERE id = :id").param("id", id)
                .query(TestPlanRepository::caseRow).optional();
    }

    /** Adds new cases to the catalog, {@value #BATCH} rows to a statement batch. */
    public void insertCases(List<Case> cases) {
        String sql = "INSERT INTO test_case (" + CASE_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        batchJdbc.batchUpdate(sql, cases, BATCH, (ps, c) -> {
            ps.setString(1, c.id());
            ps.setString(2, c.projectId());
            ps.setLong(3, c.caseNo());
            ps.setString(4, c.caseKey());
            ps.setString(5, c.keyHash());
            ps.setString(6, c.framework());
            ps.setString(7, c.displayName());
            ps.setString(8, c.sourcePath());
            ps.setString(9, c.tags());
            ps.setString(10, c.firstRevId());
            ps.setString(11, c.state().token());
            ps.setString(12, c.createdBy());
            ps.setObject(13, UtcTime.toDb(c.createdAt()));
        });
    }

    // ---- revisions

    /**
     * The revision that a manifest with this digest answers with, if any: the head itself, or a revision held for a reviewer
     * that was made from the head. A manifest that matches an older revision makes a new one, so a plan can go back.
     */
    public Optional<Revision> revisionToReuse(String project, String milestone, String manifestSha256, String headRevId) {
        if (headRevId == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT " + REVISION_COLUMNS + " FROM test_plan_rev WHERE project_id = :project "
                + "AND milestone_id = :milestone AND manifest_sha256 = :sha "
                + "AND (id = :head OR (state = 'HELD' AND parent_rev_id = :head "
                + "AND NOT EXISTS (SELECT 1 FROM test_plan_decision d WHERE d.rev_id = test_plan_rev.id))) "
                + "ORDER BY rev_no DESC")
                .param("project", project).param("milestone", milestone).param("sha", manifestSha256)
                .param("head", headRevId).query(TestPlanRepository::revisionRow).list().stream().findFirst();
    }

    public Optional<Revision> revision(String id) {
        return jdbc.sql("SELECT " + REVISION_COLUMNS + " FROM test_plan_rev WHERE id = :id").param("id", id)
                .query(TestPlanRepository::revisionRow).optional();
    }

    /** The revisions of a milestone, newest first, at most {@code limit}. */
    public List<Revision> revisions(String project, String milestone, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + REVISION_COLUMNS + " FROM test_plan_rev WHERE project_id = :project "
                + "AND milestone_id = :milestone ORDER BY rev_no DESC", ":row_count"))
                .param("project", project).param("milestone", milestone).param("row_count", limit)
                .query(TestPlanRepository::revisionRow).list();
    }

    /**
     * Revisions of a project (optionally filtered by milestone and effective state {@code COALESCE(decision, state)}), newest
     * first, before {@code beforeRevNo} ({@link Long#MAX_VALUE} for the first page), at most {@code limit}.
     */
    public List<Revision> revisionsPage(String project, String milestone, TestPlanState effectiveState, long beforeRevNo,
            int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + prefixed("r", REVISION_COLUMNS)
                + " FROM test_plan_rev r LEFT JOIN test_plan_decision d ON d.rev_id = r.id "
                + "WHERE r.project_id = :project AND r.rev_no < :before");
        if (milestone != null) {
            sql.append(" AND r.milestone_id = :milestone");
        }
        if (effectiveState != null) {
            sql.append(" AND COALESCE(d.decision, r.state) = :state");
        }
        sql.append(" ORDER BY r.rev_no DESC");
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count")).param("project", project)
                .param("before", beforeRevNo).param("row_count", limit);
        if (milestone != null) {
            spec = spec.param("milestone", milestone);
        }
        if (effectiveState != null) {
            spec = spec.param("state", effectiveState.name());
        }
        return spec.query(TestPlanRepository::revisionRow).list();
    }

    /** How many HELD revisions of a milestone still await a reviewer decision. */
    public int pendingHeldCount(String project, String milestone) {
        return jdbc.sql("SELECT COUNT(*) FROM test_plan_rev r LEFT JOIN test_plan_decision d ON d.rev_id = r.id "
                + "WHERE r.project_id = :project AND r.milestone_id = :milestone "
                + "AND r.state = 'HELD' AND d.rev_id IS NULL")
                .param("project", project).param("milestone", milestone).query(Integer.class).single();
    }

    /** Reviewer decisions on the named revisions, keyed by revision id (looked up in chunks). */
    public Map<String, Decision> decisions(Collection<String> revIds) {
        Map<String, Decision> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(revIds)) {
            jdbc.sql("SELECT rev_id, decision, reason, decided_by, decided_at FROM test_plan_decision WHERE rev_id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, n) -> new Decision(rs.getString(1), TestPlanState.valueOf(rs.getString(2)),
                            rs.getString(3), rs.getString(4), UtcTime.read(rs, "decided_at")))
                    .list().forEach(d -> out.put(d.revId(), d));
        }
        return out;
    }

    public void insertRevision(Revision r) {
        jdbc.sql("INSERT INTO test_plan_rev (" + REVISION_COLUMNS + ") VALUES (:id, :project, :milestone, :no, :parent, "
                + ":sha, :ref, :members, :added, :removed, :renamed, :disabled, :state, :held, :by, :at)")
                .param("id", r.id()).param("project", r.projectId()).param("milestone", r.milestoneId())
                .param("no", r.revNo()).param("parent", r.parentRevId()).param("sha", r.manifestSha256())
                .param("ref", r.sourceRef()).param("members", r.members()).param("added", r.added())
                .param("removed", r.removed()).param("renamed", r.renamed()).param("disabled", r.disabled())
                .param("state", r.state().name()).param("held", r.heldReason()).param("by", r.createdBy())
                .param("at", UtcTime.toDb(r.createdAt())).update();
    }

    public void insertDecision(Decision d) {
        jdbc.sql("INSERT INTO test_plan_decision (rev_id, decision, reason, decided_by, decided_at) "
                + "VALUES (:rev, :decision, :reason, :by, :at)")
                .param("rev", d.revId()).param("decision", d.decision().name()).param("reason", d.reason())
                .param("by", d.decidedBy()).param("at", UtcTime.toDb(d.decidedAt())).update();
    }

    public Optional<Decision> decision(String revId) {
        return jdbc.sql("SELECT rev_id, decision, reason, decided_by, decided_at FROM test_plan_decision WHERE rev_id = :rev")
                .param("rev", revId)
                .query((rs, n) -> new Decision(rs.getString(1), TestPlanState.valueOf(rs.getString(2)), rs.getString(3),
                        rs.getString(4), UtcTime.read(rs, "decided_at")))
                .optional();
    }

    /** Writes the members of a revision, {@value #BATCH} rows to a statement batch. */
    public void insertMembers(String revId, List<Member> members) {
        batchJdbc.batchUpdate("INSERT INTO test_plan_member (rev_id, case_id, disabled_flag) VALUES (?, ?, ?)", members,
                BATCH, (ps, m) -> {
                    ps.setString(1, revId);
                    ps.setString(2, m.caseId());
                    ps.setInt(3, m.disabled() ? 1 : 0);
                });
    }

    /** The members of a revision by case id. */
    public Map<String, Member> members(String revId) {
        Map<String, Member> out = new LinkedHashMap<>();
        jdbc.sql("SELECT case_id, disabled_flag FROM test_plan_member WHERE rev_id = :rev ORDER BY case_id")
                .param("rev", revId).query((rs, n) -> new Member(rs.getString(1), rs.getInt(2) == 1)).list()
                .forEach(m -> out.put(m.caseId(), m));
        return out;
    }

    /** The members of a revision among the cases given. */
    public Map<String, Member> membersAmong(String revId, Collection<String> caseIds) {
        Map<String, Member> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT case_id, disabled_flag FROM test_plan_member WHERE rev_id = :rev AND case_id IN (:ids)")
                    .param("rev", revId).param("ids", chunk)
                    .query((rs, n) -> new Member(rs.getString(1), rs.getInt(2) == 1)).list()
                    .forEach(m -> out.put(m.caseId(), m));
        }
        return out;
    }

    public void insertDiffs(String revId, List<Diff> diffs) {
        batchJdbc.batchUpdate("INSERT INTO test_plan_diff (rev_id, case_id, change_kind) VALUES (?, ?, ?)", diffs, BATCH,
                (ps, d) -> {
                    ps.setString(1, revId);
                    ps.setString(2, d.caseId());
                    ps.setString(3, d.change().name());
                });
    }

    /** The differences of a revision, in the order of the case, after {@code afterCase} (empty for the first page). */
    public List<Diff> diffs(String revId, String afterCase, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT case_id, change_kind FROM test_plan_diff WHERE rev_id = :rev "
                + "AND case_id > :after ORDER BY case_id", ":row_count"))
                .param("rev", revId).param("after", afterCase).param("row_count", limit)
                .query((rs, n) -> new Diff(rs.getString(1), TestPlanChange.valueOf(rs.getString(2)))).list();
    }

    public void insertAliases(String project, String revId, List<Alias> aliases) {
        for (Alias a : aliases) {
            jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, rev_id) "
                    + "VALUES (:project, :old, :new, :rev)")
                    .param("project", project).param("old", a.oldCaseId()).param("new", a.newCaseId()).param("rev", revId)
                    .update();
        }
    }

    /** The case that each of the given old cases was renamed to last, where one was. */
    public Map<String, String> aliasesOf(String project, Collection<String> oldCaseIds) {
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(oldCaseIds)) {
            jdbc.sql("SELECT a.old_case_id, a.new_case_id FROM test_case_alias a JOIN test_plan_rev r ON r.id = a.rev_id "
                    + "WHERE a.project_id = :project AND a.old_case_id IN (:ids) ORDER BY r.rev_no")
                    .param("project", project).param("ids", chunk)
                    .query((rs, n) -> new Alias(rs.getString(1), rs.getString(2))).list()
                    .forEach(a -> out.put(a.oldCaseId(), a.newCaseId()));
        }
        return out;
    }

    /** Every rename involving {@code caseId} (either as the old id or the new id), ordered by revision number. */
    public List<CaseAlias> aliasesByCase(String project, String caseId) {
        return jdbc.sql("SELECT a.old_case_id, a.new_case_id, a.rev_id FROM test_case_alias a "
                + "JOIN test_plan_rev r ON r.id = a.rev_id WHERE a.project_id = :project "
                + "AND (a.old_case_id = :case OR a.new_case_id = :case) ORDER BY r.rev_no, a.old_case_id")
                .param("project", project).param("case", caseId)
                .query((rs, n) -> new CaseAlias(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    /** Current milestone head plans that include {@code caseId}, ordered by milestone id. */
    public List<CaseMilestone> caseMilestones(String project, String caseId) {
        return jdbc.sql("SELECT h.milestone_id, h.head_rev_id, m.disabled_flag FROM test_plan_head h "
                + "JOIN test_plan_member m ON m.rev_id = h.head_rev_id WHERE h.project_id = :project "
                + "AND h.head_rev_id IS NOT NULL AND m.case_id = :case ORDER BY h.milestone_id")
                .param("project", project).param("case", caseId)
                .query((rs, n) -> new CaseMilestone(rs.getString(1), rs.getString(2), rs.getInt(3) == 1)).list();
    }

    /**
     * Keyset page of enabled head-revision members that are not waived and either have no counted state since
     * {@code headSeq}, have a non-PASS outcome, or have {@code flaky_flag = 1} (which the caller verifies against the
     * unstable window), ordered by {@code case_id} after {@code afterCaseId}.
     */
    public List<UnmetCandidate> unmetCandidatesPage(String project, String milestone, String headRevId, long headSeq,
            String afterCaseId, int limit) {
        String sql = "SELECT m.case_id, c.case_key, c.display_name, s.outcome, s.flaky_flag "
                + "FROM test_plan_member m JOIN test_case c ON c.id = m.case_id "
                + "LEFT JOIN test_case_state s ON s.project_id = :project AND s.milestone_id = :milestone "
                + "AND s.case_id = m.case_id AND s.plan_rev_id = :rev AND s.publish_seq > :headSeq "
                + "WHERE m.rev_id = :rev AND m.disabled_flag = 0 AND m.case_id > :after "
                + "AND NOT EXISTS (SELECT 1 FROM test_case_waiver w WHERE w.project_id = :project "
                + "AND w.milestone_id = :milestone AND w.case_id = m.case_id AND w.plan_rev_id = :rev "
                + "AND w.state = 'APPROVED') "
                + "AND (s.case_id IS NULL OR s.outcome <> 'PASS' OR s.flaky_flag = 1) "
                + "ORDER BY m.case_id";
        return jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("project", project).param("milestone", milestone).param("rev", headRevId)
                .param("headSeq", headSeq).param("after", afterCaseId).param("row_count", limit)
                .query((rs, n) -> {
                    String rawOutcome = rs.getString(4);
                    return new UnmetCandidate(rs.getString(1), rs.getString(2), rs.getString(3),
                            rawOutcome == null ? null : TestOutcome.valueOf(rawOutcome), rs.getInt(5) == 1);
                }).list();
    }

    // ---- head

    public Optional<Head> head(String project, String milestone) {
        return jdbc.sql("SELECT project_id, milestone_id, head_rev_id, head_seq, publish_seq, version FROM test_plan_head "
                + "WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).query(TestPlanRepository::headRow).optional();
    }

    /** The heads of the plans of the milestones of a project, by milestone. */
    public Map<String, Head> heads(String project) {
        Map<String, Head> out = new LinkedHashMap<>();
        jdbc.sql("SELECT project_id, milestone_id, head_rev_id, head_seq, publish_seq, version FROM test_plan_head "
                + "WHERE project_id = :project ORDER BY milestone_id")
                .param("project", project).query(TestPlanRepository::headRow).list()
                .forEach(h -> out.put(h.milestoneId(), h));
        return out;
    }

    /** The head of a milestone, made empty (no revision, sequences 0) when the milestone has none yet. */
    public Head headOrCreate(String project, String milestone) {
        return head(project, milestone).orElseGet(() -> {
            jdbc.sql("INSERT INTO test_plan_head (project_id, milestone_id, head_rev_id, head_seq, publish_seq, version) "
                    + "VALUES (:project, :milestone, NULL, 0, 0, 0)")
                    .param("project", project).param("milestone", milestone).update();
            return new Head(project, milestone, null, 0, 0, 0);
        });
    }

    /**
     * Moves the head to {@code revId}: the publication sequence goes up by one and the head starts there, so results published
     * before it do not count for the new revision. Guarded by the version the caller read.
     */
    public Head moveHead(Head read, String revId) {
        long seq = read.publishSeq() + 1;
        int updated = jdbc.sql("UPDATE test_plan_head SET head_rev_id = :rev, head_seq = :seq, publish_seq = :seq, "
                + "version = version + 1 WHERE project_id = :project AND milestone_id = :milestone AND version = :version")
                .param("rev", revId).param("seq", seq).param("project", read.projectId())
                .param("milestone", read.milestoneId()).param("version", read.version()).update();
        if (updated != 1) {
            throw new IllegalStateException("the head of the plan changed under its project lock: " + read.milestoneId());
        }
        return new Head(read.projectId(), read.milestoneId(), revId, seq, seq, read.version() + 1);
    }

    /** Takes the next publication sequence of a milestone for a run; the head revision stays. */
    public long nextPublishSeq(Head read) {
        long seq = read.publishSeq() + 1;
        int updated = jdbc.sql("UPDATE test_plan_head SET publish_seq = :seq, version = version + 1 "
                + "WHERE project_id = :project AND milestone_id = :milestone AND version = :version")
                .param("seq", seq).param("project", read.projectId()).param("milestone", read.milestoneId())
                .param("version", read.version()).update();
        if (updated != 1) {
            throw new IllegalStateException("the head of the plan changed under its project lock: " + read.milestoneId());
        }
        return seq;
    }

    private static Case caseRow(ResultSet rs, int n) throws SQLException {
        return new Case(rs.getString("id"), rs.getString("project_id"), rs.getLong("case_no"), rs.getString("case_key"),
                rs.getString("key_hash"), rs.getString("framework"), rs.getString("display_name"),
                rs.getString("source_path"), rs.getString("case_tags"), rs.getString("first_rev_id"),
                TestCaseState.valueOf(rs.getString("state")), rs.getString("created_by"), UtcTime.read(rs, "created_at"));
    }

    private static Revision revisionRow(ResultSet rs, int n) throws SQLException {
        return new Revision(rs.getString("id"), rs.getString("project_id"), rs.getString("milestone_id"),
                rs.getLong("rev_no"), rs.getString("parent_rev_id"), rs.getString("manifest_sha256"),
                rs.getString("source_ref"), rs.getInt("member_count"), rs.getInt("added_count"), rs.getInt("removed_count"),
                rs.getInt("renamed_count"), rs.getInt("disabled_count"), TestPlanState.valueOf(rs.getString("state")),
                rs.getString("held_reason"), rs.getString("created_by"), UtcTime.read(rs, "created_at"));
    }

    private static Head headRow(ResultSet rs, int n) throws SQLException {
        return new Head(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6));
    }

    private static String prefixed(String alias, String columns) {
        StringBuilder out = new StringBuilder();
        for (String column : columns.split(", ")) {
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(alias).append('.').append(column);
        }
        return out.toString();
    }

    /** The ids of a list of cases, for the callers that only need them. */
    public static List<String> ids(Collection<Case> cases) {
        List<String> out = new ArrayList<>(cases.size());
        cases.forEach(c -> out.add(c.id()));
        return out;
    }
}
