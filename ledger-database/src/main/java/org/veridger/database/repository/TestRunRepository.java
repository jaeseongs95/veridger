// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The runs of test cases, their results and where each case of a milestone stands. A run is bound to the revision of the plan
 * that was the head when it began; its results are written once. When a run is published, the latest state of each of its
 * cases moves to it unless a later publication already wrote that case ({@code publish_seq} guard), and the summary of the
 * milestone is counted again. Like every repository it joins the transaction of its caller and opens none.
 */
@Repository
public class TestRunRepository {

    /** One run. */
    public record Run(String id, String projectId, String milestoneId, long runNo, String planRevId, String runKey,
            String paramsSha256, String environment, TestRunSource source, String ciSubject, String ciRef, String ciCommit,
            int expectedShards, TestRunState state, Long publishSeq, int pass, int fail, int error, int skip, int flaky,
            String createdBy, Instant createdAt, Instant publishedAt, long version) {
    }

    /** One result of a run. */
    public record Result(String caseId, int shardNo, TestOutcome outcome, boolean flaky, int attempts, Long durationMs,
            String message) {
    }

    /** Where a case of a milestone stands: its latest published result and the publication that wrote it. */
    public record CaseState(String caseId, String planRevId, TestOutcome outcome, boolean flaky, String lastRunId,
            long publishSeq, Instant resultAt) {
    }

    /** The counts of the head revision of a milestone as last published. */
    public record Summary(String projectId, String milestoneId, String headRevId, int members, int pass, int fail,
            int notRun, int waived, long publishSeq) {
    }

    private static final String RUN_COLUMNS = "id, project_id, milestone_id, run_no, plan_rev_id, run_key, params_sha256, "
            + "environment, source, ci_subject, ci_ref, ci_commit, expected_shards, state, publish_seq, pass_count, "
            + "fail_count, error_count, skip_count, flaky_count, created_by, created_at, published_at, version";

    private static final String FLAKY_IN_WINDOW_ALL_SQL =
            "SELECT r.case_id, r.flaky_flag FROM test_result r JOIN test_run u ON u.id = r.run_id "
                    + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND u.plan_rev_id = :rev "
                    + "AND u.state = 'PUBLISHED' AND u.publish_seq > :seq AND r.case_id IN (:ids) "
                    + "ORDER BY r.case_id, u.publish_seq DESC";

    private static final String FLAKY_IN_WINDOW_NO_CI_SQL =
            "SELECT r.case_id, r.flaky_flag FROM test_result r JOIN test_run u ON u.id = r.run_id "
                    + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND u.plan_rev_id = :rev "
                    + "AND u.state = 'PUBLISHED' AND u.publish_seq > :seq AND u.source <> 'CI' AND r.case_id IN (:ids) "
                    + "ORDER BY r.case_id, u.publish_seq DESC";

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    public TestRunRepository(JdbcClient jdbc, JdbcTemplate batchJdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public Optional<Run> runByKey(String project, String runKey) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project AND run_key = :key")
                .param("project", project).param("key", runKey).query(TestRunRepository::runRow).optional();
    }

    public Optional<Run> run(String id) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM test_run WHERE id = :id").param("id", id)
                .query(TestRunRepository::runRow).optional();
    }

    /** The runs of a milestone, newest first, at most {@code limit}. */
    public List<Run> runs(String project, String milestone, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project "
                + "AND milestone_id = :milestone ORDER BY run_no DESC", ":row_count"))
                .param("project", project).param("milestone", milestone).param("row_count", limit)
                .query(TestRunRepository::runRow).list();
    }

    /** The runs of a milestone, newest first, before the run numbered {@code beforeNo} ({@link Long#MAX_VALUE}: from the newest). */
    public List<Run> runPage(String project, String milestone, long beforeNo, int limit) {
        return runPage(project, milestone, null, null, beforeNo, limit);
    }

    /**
     * Runs of a project (optionally filtered by milestone, state, and source), newest first, before {@code beforeNo}
     * ({@link Long#MAX_VALUE} for the first page), at most {@code limit}.
     */
    public List<Run> runPage(String project, String milestone, TestRunState state, TestRunSource source, long beforeNo,
            int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project "
                + "AND run_no < :before");
        if (milestone != null) {
            sql.append(" AND milestone_id = :milestone");
        }
        if (state != null) {
            sql.append(" AND state = :state");
        }
        if (source != null) {
            sql.append(" AND source = :source");
        }
        sql.append(" ORDER BY run_no DESC");
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count")).param("project", project)
                .param("before", beforeNo).param("row_count", limit);
        if (milestone != null) {
            spec = spec.param("milestone", milestone);
        }
        if (state != null) {
            spec = spec.param("state", state.name());
        }
        if (source != null) {
            spec = spec.param("source", source.name());
        }
        return spec.query(TestRunRepository::runRow).list();
    }

    /** Writes a run as it begins (state OPEN or, for one written whole, the state the caller gives). */
    public void insertRun(Run r) {
        jdbc.sql("INSERT INTO test_run (" + RUN_COLUMNS + ") VALUES (:id, :project, :milestone, :no, :rev, :key, :params, "
                + ":environment, :source, :subject, :ref, :commitSha, :shards, :state, :seq, :pass, :fail, :error, :skip, "
                + ":flaky, :by, :at, :published, :version)")
                .param("id", r.id()).param("project", r.projectId()).param("milestone", r.milestoneId())
                .param("no", r.runNo()).param("rev", r.planRevId()).param("key", r.runKey())
                .param("params", r.paramsSha256()).param("environment", r.environment())
                .param("source", r.source().name()).param("subject", r.ciSubject()).param("ref", r.ciRef())
                .param("commitSha", r.ciCommit()).param("shards", r.expectedShards()).param("state", r.state().name())
                .param("seq", r.publishSeq(), Types.BIGINT).param("pass", r.pass()).param("fail", r.fail())
                .param("error", r.error()).param("skip", r.skip()).param("flaky", r.flaky()).param("by", r.createdBy())
                .param("at", UtcTime.toDb(r.createdAt()))
                .param("published", r.publishedAt() == null ? null : UtcTime.toDb(r.publishedAt()), Types.TIMESTAMP)
                .param("version", r.version()).update();
    }

    /** A recorded shard of a run: the SHA-256 of its rows and their count. */
    public record Shard(int shardNo, String payloadSha256, int rowCount) {
    }

    /** The recorded shards of a run, in their order. */
    public List<Shard> shardsOf(String runId) {
        return jdbc.sql("SELECT shard_no, payload_sha256, row_count FROM test_run_shard WHERE run_id = :run ORDER BY shard_no")
                .param("run", runId).query((rs, n) -> new Shard(rs.getInt(1), rs.getString(2), rs.getInt(3))).list();
    }

    /** Records a shard of a run; false when the shard was already recorded (a resend). */
    public boolean insertShard(String runId, int shardNo, String payloadSha256, int rows, String uploadedBy, Instant at) {
        Integer seen = jdbc.sql("SELECT COUNT(*) FROM test_run_shard WHERE run_id = :run AND shard_no = :no")
                .param("run", runId).param("no", shardNo).query(Integer.class).single();
        if (seen > 0) {
            return false;
        }
        jdbc.sql("INSERT INTO test_run_shard (run_id, shard_no, payload_sha256, row_count, uploaded_by, created_at) "
                + "VALUES (:run, :no, :sha, :rows, :by, :at)")
                .param("run", runId).param("no", shardNo).param("sha", payloadSha256).param("rows", rows)
                .param("by", uploadedBy).param("at", UtcTime.toDb(at)).update();
        return true;
    }

    /** Writes the results of a run, {@value #BATCH} rows to a statement batch. */
    public void insertResults(String runId, List<Result> results) {
        batchJdbc.batchUpdate("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts, duration_ms, "
                + "message) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", results, BATCH, (ps, r) -> {
                    ps.setString(1, runId);
                    ps.setString(2, r.caseId());
                    ps.setInt(3, r.shardNo());
                    ps.setString(4, r.outcome().name());
                    ps.setInt(5, r.flaky() ? 1 : 0);
                    ps.setInt(6, r.attempts());
                    if (r.durationMs() == null) {
                        ps.setNull(7, Types.BIGINT);
                    } else {
                        ps.setLong(7, r.durationMs());
                    }
                    ps.setString(8, r.message());
                });
    }

    /** The results of a run, in the order of the case. */
    public List<Result> results(String runId) {
        return jdbc.sql("SELECT case_id, shard_no, outcome, flaky_flag, attempts, duration_ms, message FROM test_result "
                + "WHERE run_id = :run ORDER BY case_id")
                .param("run", runId).query(TestRunRepository::resultRow).list();
    }

    /** The results of a run in the order of the case, after {@code afterCase} (empty: from the first), at most {@code limit}. */
    public List<Result> resultPage(String runId, String afterCase, boolean unmetOnly, int limit) {
        return resultPage(runId, afterCase, unmetOnly, null, null, limit);
    }

    /**
     * Results of a run in case-id order after {@code afterCase}, optionally filtered to non-PASS ({@code unmetOnly}), a
     * single {@code outcome}, or a case-key substring ({@code containsKey}, case ignored).
     */
    public List<Result> resultPage(String runId, String afterCase, boolean unmetOnly, TestOutcome outcome,
            String containsKey, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT r.case_id, r.shard_no, r.outcome, r.flaky_flag, r.attempts, r.duration_ms, r.message "
                        + "FROM test_result r");
        if (containsKey != null) {
            sql.append(" JOIN test_case c ON c.id = r.case_id");
        }
        sql.append(" WHERE r.run_id = :run AND r.case_id > :after");
        if (unmetOnly) {
            sql.append(" AND r.outcome <> 'PASS'");
        }
        if (outcome != null) {
            sql.append(" AND r.outcome = :outcome");
        }
        if (containsKey != null) {
            sql.append(" AND LOWER(c.case_key) LIKE LOWER(:contains) ESCAPE '\\'");
        }
        sql.append(" ORDER BY r.case_id");
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count")).param("run", runId)
                .param("after", afterCase).param("row_count", limit);
        if (outcome != null) {
            spec = spec.param("outcome", outcome.name());
        }
        if (containsKey != null) {
            spec = spec.param("contains", LikePattern.contains(containsKey));
        }
        return spec.query(TestRunRepository::resultRow).list();
    }

    /**
     * Publishes a run: its state, its sequence and its counts; guarded by the version that the caller read and by the run not
     * being published yet.
     */
    public void publish(Run read, long publishSeq, int pass, int fail, int error, int skip, int flaky, Instant at) {
        int updated = jdbc.sql("UPDATE test_run SET state = 'PUBLISHED', publish_seq = :seq, published_at = :at, "
                + "pass_count = :pass, fail_count = :fail, error_count = :error, skip_count = :skip, flaky_count = :flaky, "
                + "version = version + 1 WHERE id = :id AND version = :version AND state <> 'PUBLISHED'")
                .param("seq", publishSeq).param("at", UtcTime.toDb(at)).param("pass", pass).param("fail", fail)
                .param("error", error).param("skip", skip).param("flaky", flaky).param("id", read.id())
                .param("version", read.version()).update();
        if (updated != 1) {
            throw new IllegalStateException("the run changed under its project lock: " + read.id());
        }
    }

    /**
     * Moves the state of each case of the run to its result, unless a publication after {@code publishSeq} already wrote the
     * case. The rows of one milestone are written by the caller that holds its project, so the read and the write below see
     * the same rows.
     */
    public void applyResults(String project, String milestone, Run run, List<Result> results, long publishSeq, Instant at) {
        Map<String, Long> current = new HashMap<>();
        for (List<String> chunk : InLists.chunks(results.stream().map(Result::caseId).toList())) {
            jdbc.sql("SELECT case_id, publish_seq FROM test_case_state WHERE project_id = :project "
                    + "AND milestone_id = :milestone AND case_id IN (:ids)")
                    .param("project", project).param("milestone", milestone).param("ids", chunk)
                    .query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2))).list()
                    .forEach(e -> current.put(e.getKey(), e.getValue()));
        }
        List<Result> inserts = results.stream().filter(r -> !current.containsKey(r.caseId())).toList();
        List<Result> updates = results.stream()
                .filter(r -> current.containsKey(r.caseId()) && current.get(r.caseId()) < publishSeq).toList();
        java.time.LocalDateTime when = UtcTime.toDb(at);
        batchJdbc.batchUpdate("INSERT INTO test_case_state (project_id, milestone_id, case_id, plan_rev_id, outcome, "
                + "flaky_flag, last_run_id, publish_seq, result_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", inserts, BATCH,
                (ps, r) -> {
                    ps.setString(1, project);
                    ps.setString(2, milestone);
                    ps.setString(3, r.caseId());
                    ps.setString(4, run.planRevId());
                    ps.setString(5, r.outcome().name());
                    ps.setInt(6, r.flaky() ? 1 : 0);
                    ps.setString(7, run.id());
                    ps.setLong(8, publishSeq);
                    ps.setObject(9, when);
                });
        batchJdbc.batchUpdate("UPDATE test_case_state SET plan_rev_id = ?, outcome = ?, flaky_flag = ?, last_run_id = ?, "
                + "publish_seq = ?, result_at = ? WHERE project_id = ? AND milestone_id = ? AND case_id = ? "
                + "AND publish_seq < ?", updates, BATCH, (ps, r) -> {
                    ps.setString(1, run.planRevId());
                    ps.setString(2, r.outcome().name());
                    ps.setInt(3, r.flaky() ? 1 : 0);
                    ps.setString(4, run.id());
                    ps.setLong(5, publishSeq);
                    ps.setObject(6, when);
                    ps.setString(7, project);
                    ps.setString(8, milestone);
                    ps.setString(9, r.caseId());
                    ps.setLong(10, publishSeq);
                });
    }

    /** The counts of the results of a run by outcome, and how many passed only on a retry. */
    public record Tally(int pass, int fail, int error, int skip, int flaky) {

        public int total() {
            return pass + fail + error + skip;
        }
    }

    public Tally tally(String runId) {
        int[] counts = new int[5];
        jdbc.sql("SELECT outcome, flaky_flag, COUNT(*) FROM test_result WHERE run_id = :run GROUP BY outcome, flaky_flag")
                .param("run", runId).query((rs, n) -> {
                    int count = rs.getInt(3);
                    counts[TestOutcome.valueOf(rs.getString(1)).ordinal()] += count;
                    if (rs.getInt(2) == 1) {
                        counts[4] += count;
                    }
                    return null;
                }).list();
        return new Tally(counts[TestOutcome.PASS.ordinal()], counts[TestOutcome.FAIL.ordinal()],
                counts[TestOutcome.ERROR.ordinal()], counts[TestOutcome.SKIP.ordinal()], counts[4]);
    }

    /** How many shards of a run are recorded. */
    public int shards(String runId) {
        return jdbc.sql("SELECT COUNT(*) FROM test_run_shard WHERE run_id = :run").param("run", runId).query(Integer.class)
                .single();
    }

    /**
     * Moves a run that is not published to another state that is not PUBLISHED (OPEN, SEALED with its count of shards,
     * FAILED_IMPORT, ABANDONED), guarded by the version that the caller read; false when the run changed meanwhile.
     */
    public boolean move(Run read, TestRunState to, int expectedShards) {
        if (to == TestRunState.PUBLISHED) {
            throw new IllegalArgumentException("a run is published by publish");
        }
        return jdbc.sql("UPDATE test_run SET state = :state, expected_shards = :shards, version = version + 1 "
                + "WHERE id = :id AND version = :version AND state <> 'PUBLISHED'")
                .param("state", to.name()).param("shards", expectedShards).param("id", read.id())
                .param("version", read.version()).update() == 1;
    }

    /**
     * Opens again a run whose file was refused or that was given up, bound to the head revision of now and the new digest of its
     * parameters; false when the run changed meanwhile or holds a shard. Shards and results are written once and never deleted,
     * so only a run that holds none opens again.
     */
    public boolean reopen(Run read, String planRevId, String paramsSha256, String environment) {
        if (read.state() != TestRunState.FAILED_IMPORT && read.state() != TestRunState.ABANDONED) {
            throw new IllegalArgumentException("only a refused or abandoned run opens again: " + read.id());
        }
        return jdbc.sql("UPDATE test_run SET state = 'OPEN', plan_rev_id = :rev, params_sha256 = :params, "
                + "environment = :environment, expected_shards = 1, version = version + 1 WHERE id = :id AND version = :version "
                + "AND NOT EXISTS (SELECT 1 FROM test_run_shard s WHERE s.run_id = :id)")
                .param("rev", planRevId).param("params", paramsSha256).param("environment", environment, Types.VARCHAR)
                .param("id", read.id()).param("version", read.version()).update() == 1;
    }

    /**
     * Moves the state of each case of the run to its result as the rows of {@code test_result} hold it, unless a publication
     * after {@code publishSeq} already wrote the case: one insert and one update over the whole run, so a run of many results
     * is written without reading its results into memory. The caller holds the project of the milestone.
     */
    public void applyRun(String project, String milestone, Run run, long publishSeq, Instant at) {
        java.time.LocalDateTime when = UtcTime.toDb(at);
        jdbc.sql("UPDATE test_case_state SET plan_rev_id = :rev, "
                + "outcome = (SELECT r.outcome FROM test_result r WHERE r.run_id = :run "
                + "AND r.case_id = test_case_state.case_id), "
                + "flaky_flag = (SELECT r.flaky_flag FROM test_result r WHERE r.run_id = :run "
                + "AND r.case_id = test_case_state.case_id), "
                + "last_run_id = :run, publish_seq = :seq, result_at = :at "
                + "WHERE project_id = :project AND milestone_id = :milestone AND publish_seq < :seq "
                + "AND EXISTS (SELECT 1 FROM test_result r WHERE r.run_id = :run AND r.case_id = test_case_state.case_id)")
                .param("rev", run.planRevId()).param("run", run.id()).param("seq", publishSeq).param("at", when)
                .param("project", project).param("milestone", milestone).update();
        jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, plan_rev_id, outcome, flaky_flag, "
                + "last_run_id, publish_seq, result_at) SELECT :project, :milestone, r.case_id, :rev, r.outcome, "
                + "r.flaky_flag, :run, :seq, :at FROM test_result r WHERE r.run_id = :run AND NOT EXISTS "
                + "(SELECT 1 FROM test_case_state s WHERE s.project_id = :project AND s.milestone_id = :milestone "
                + "AND s.case_id = r.case_id)")
                .param("project", project).param("milestone", milestone).param("rev", run.planRevId())
                .param("run", run.id()).param("seq", publishSeq).param("at", when).update();
    }

    /** Runs that are still OPEN or SEALED and began before {@code before}, oldest first. */
    public List<Run> unfinishedBefore(Instant before, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS + " FROM test_run WHERE state IN ('OPEN', 'SEALED') "
                + "AND created_at < :before ORDER BY created_at, id", ":row_count"))
                .param("before", UtcTime.toDb(before)).param("row_count", limit).query(TestRunRepository::runRow).list();
    }

    /**
     * The states of the cases of a milestone that count for its head: written for the head revision by a publication after the
     * head moved there. A state written for another revision, or before the head moved (a revert to an older revision), does
     * not count.
     */
    public Map<String, CaseState> countedStates(String project, String milestone, String headRevId, long headSeq) {
        return countedStates(project, milestone, headRevId, headSeq, true);
    }

    /**
     * The states of the cases of a milestone that count for its head. When {@code includeCi} is {@code false},
     * published runs with {@code source = 'CI'} are excluded so {@code test_ci_gate=N} projects do not count CI runs
     * toward test gate satisfaction while still retaining CI runs for display.
     */
    public Map<String, CaseState> countedStates(String project, String milestone, String headRevId, long headSeq,
            boolean includeCi) {
        Map<String, CaseState> out = new HashMap<>();
        if (includeCi) {
            jdbc.sql("SELECT case_id, plan_rev_id, outcome, flaky_flag, last_run_id, publish_seq, result_at FROM test_case_state "
                    + "WHERE project_id = :project AND milestone_id = :milestone AND plan_rev_id = :rev AND publish_seq > :seq")
                    .param("project", project).param("milestone", milestone).param("rev", headRevId).param("seq", headSeq)
                    .query(TestRunRepository::stateRow).list().forEach(s -> out.put(s.caseId(), s));
            return out;
        }
        jdbc.sql("SELECT r.case_id, u.plan_rev_id, r.outcome, r.flaky_flag, u.id AS last_run_id, u.publish_seq, "
                + "u.published_at AS result_at FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND u.plan_rev_id = :rev "
                + "AND u.state = 'PUBLISHED' AND u.publish_seq > :seq AND u.source <> 'CI' "
                + "ORDER BY u.publish_seq DESC")
                .param("project", project).param("milestone", milestone).param("rev", headRevId).param("seq", headSeq)
                .query(TestRunRepository::stateRow).list().forEach(s -> out.putIfAbsent(s.caseId(), s));
        return out;
    }

    /** Counted states for only the given {@code caseIds} (looked up in chunks), avoiding full-milestone loads. */
    public Map<String, CaseState> countedStatesAmong(String project, String milestone, String headRevId, long headSeq,
            Collection<String> caseIds) {
        return countedStatesAmong(project, milestone, headRevId, headSeq, caseIds, true);
    }

    /** Variant of {@link #countedStatesAmong} excluding {@code source = 'CI'} runs when {@code includeCi} is {@code false}. */
    public Map<String, CaseState> countedStatesAmong(String project, String milestone, String headRevId, long headSeq,
            Collection<String> caseIds, boolean includeCi) {
        Map<String, CaseState> out = new HashMap<>();
        if (includeCi) {
            for (List<String> chunk : InLists.chunks(caseIds)) {
                jdbc.sql("SELECT case_id, plan_rev_id, outcome, flaky_flag, last_run_id, publish_seq, result_at "
                        + "FROM test_case_state WHERE project_id = :project AND milestone_id = :milestone "
                        + "AND plan_rev_id = :rev AND publish_seq > :seq AND case_id IN (:ids)")
                        .param("project", project).param("milestone", milestone).param("rev", headRevId)
                        .param("seq", headSeq).param("ids", chunk).query(TestRunRepository::stateRow).list()
                        .forEach(s -> out.put(s.caseId(), s));
            }
            return out;
        }
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT r.case_id, u.plan_rev_id, r.outcome, r.flaky_flag, u.id AS last_run_id, u.publish_seq, "
                    + "u.published_at AS result_at FROM test_result r JOIN test_run u ON u.id = r.run_id "
                    + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND u.plan_rev_id = :rev "
                    + "AND u.state = 'PUBLISHED' AND u.publish_seq > :seq AND u.source <> 'CI' "
                    + "AND r.case_id IN (:ids) ORDER BY u.publish_seq DESC")
                    .param("project", project).param("milestone", milestone).param("rev", headRevId)
                    .param("seq", headSeq).param("ids", chunk).query(TestRunRepository::stateRow).list()
                    .forEach(s -> out.putIfAbsent(s.caseId(), s));
        }
        return out;
    }

    /**
     * How many of the latest {@code window} published results of each case (in runs of the head revision published after the
     * head moved there) passed only on a retry; asked only for the cases whose latest result did.
     */
    public Map<String, Integer> flakyInWindow(String project, String milestone, String headRevId, long headSeq,
            Collection<String> caseIds, int window) {
        return flakyInWindow(project, milestone, headRevId, headSeq, caseIds, window, true);
    }

    /** Variant of {@link #flakyInWindow} excluding {@code source = 'CI'} runs when {@code includeCi} is {@code false}. */
    public Map<String, Integer> flakyInWindow(String project, String milestone, String headRevId, long headSeq,
            Collection<String> caseIds, int window, boolean includeCi) {
        Map<String, Integer> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            Map<String, List<Integer>> flags = new HashMap<>();
            var query = includeCi ? jdbc.sql(FLAKY_IN_WINDOW_ALL_SQL) : jdbc.sql(FLAKY_IN_WINDOW_NO_CI_SQL);
            query.param("project", project).param("milestone", milestone).param("rev", headRevId).param("seq", headSeq)
                    .param("ids", chunk).query((rs, n) -> Map.entry(rs.getString(1), rs.getInt(2))).list()
                    .forEach(e -> flags.computeIfAbsent(e.getKey(), k -> new java.util.ArrayList<>()).add(e.getValue()));
            flags.forEach((id, list) -> out.put(id,
                    list.stream().limit(window).mapToInt(Integer::intValue).sum()));
        }
        return out;
    }

    public Optional<Summary> summary(String project, String milestone) {
        return jdbc.sql("SELECT project_id, milestone_id, head_rev_id, member_count, pass_count, fail_count, not_run_count, "
                + "waived_count, publish_seq FROM test_ms_summary WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).query(TestRunRepository::summaryRow).optional();
    }

    /** The summaries of the milestones of a project, by milestone. */
    public Map<String, Summary> summaries(String project) {
        Map<String, Summary> out = new HashMap<>();
        jdbc.sql("SELECT project_id, milestone_id, head_rev_id, member_count, pass_count, fail_count, not_run_count, "
                + "waived_count, publish_seq FROM test_ms_summary WHERE project_id = :project ORDER BY milestone_id")
                .param("project", project).query(TestRunRepository::summaryRow).list()
                .forEach(s -> out.put(s.milestoneId(), s));
        return out;
    }

    /** Writes the summary of a milestone, replacing the one before. */
    public void putSummary(Summary s) {
        int updated = jdbc.sql("UPDATE test_ms_summary SET head_rev_id = :rev, member_count = :members, pass_count = :pass, "
                + "fail_count = :fail, not_run_count = :notRun, waived_count = :waived, publish_seq = :seq "
                + "WHERE project_id = :project AND milestone_id = :milestone")
                .param("rev", s.headRevId()).param("members", s.members()).param("pass", s.pass()).param("fail", s.fail())
                .param("notRun", s.notRun()).param("waived", s.waived()).param("seq", s.publishSeq())
                .param("project", s.projectId()).param("milestone", s.milestoneId()).update();
        if (updated == 0) {
            jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, head_rev_id, member_count, pass_count, "
                    + "fail_count, not_run_count, waived_count, publish_seq) VALUES (:project, :milestone, :rev, :members, "
                    + ":pass, :fail, :notRun, :waived, :seq)")
                    .param("rev", s.headRevId()).param("members", s.members()).param("pass", s.pass())
                    .param("fail", s.fail()).param("notRun", s.notRun()).param("waived", s.waived())
                    .param("seq", s.publishSeq()).param("project", s.projectId()).param("milestone", s.milestoneId())
                    .update();
        }
    }

    /** The latest published results of one case in a milestone, newest first. */
    public List<Map.Entry<Run, Result>> caseResults(String project, String milestone, String caseId, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + prefixed("u") + ", r.case_id, r.shard_no, r.outcome, r.flaky_flag, "
                + "r.attempts, r.duration_ms, r.message FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND u.state = 'PUBLISHED' "
                + "AND r.case_id = :case ORDER BY u.publish_seq DESC", ":row_count"))
                .param("project", project).param("milestone", milestone).param("case", caseId).param("row_count", limit)
                .query((rs, n) -> Map.entry(runRow(rs, n), resultRow(rs, n))).list();
    }

    /** Published results of one case across all milestones of a project, newest run first, before {@code beforeRunNo}. */
    public List<Map.Entry<Run, Result>> caseResultsPage(String project, String caseId, long beforeRunNo, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + prefixed("u") + ", r.case_id, r.shard_no, r.outcome, r.flaky_flag, "
                + "r.attempts, r.duration_ms, r.message FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = :project AND u.state = 'PUBLISHED' AND r.case_id = :case "
                + "AND u.run_no < :before ORDER BY u.run_no DESC", ":row_count"))
                .param("project", project).param("case", caseId).param("before", beforeRunNo).param("row_count", limit)
                .query((rs, n) -> Map.entry(runRow(rs, n), resultRow(rs, n))).list();
    }

    private static String prefixed(String alias) {
        StringBuilder out = new StringBuilder();
        for (String column : RUN_COLUMNS.split(", ")) {
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(alias).append('.').append(column);
        }
        return out.toString();
    }

    private static Run runRow(ResultSet rs, int n) throws SQLException {
        long seq = rs.getLong("publish_seq");
        Long publishSeq = rs.wasNull() ? null : seq;
        return new Run(rs.getString("id"), rs.getString("project_id"), rs.getString("milestone_id"), rs.getLong("run_no"),
                rs.getString("plan_rev_id"), rs.getString("run_key"), rs.getString("params_sha256"),
                rs.getString("environment"), TestRunSource.valueOf(rs.getString("source")), rs.getString("ci_subject"),
                rs.getString("ci_ref"), rs.getString("ci_commit"), rs.getInt("expected_shards"),
                TestRunState.valueOf(rs.getString("state")), publishSeq, rs.getInt("pass_count"), rs.getInt("fail_count"),
                rs.getInt("error_count"), rs.getInt("skip_count"), rs.getInt("flaky_count"), rs.getString("created_by"),
                UtcTime.read(rs, "created_at"), UtcTime.read(rs, "published_at"), rs.getLong("version"));
    }

    private static Result resultRow(ResultSet rs, int n) throws SQLException {
        long duration = rs.getLong("duration_ms");
        Long durationMs = rs.wasNull() ? null : duration;
        return new Result(rs.getString("case_id"), rs.getInt("shard_no"), TestOutcome.valueOf(rs.getString("outcome")),
                rs.getInt("flaky_flag") == 1, rs.getInt("attempts"), durationMs, rs.getString("message"));
    }

    private static CaseState stateRow(ResultSet rs, int n) throws SQLException {
        return new CaseState(rs.getString("case_id"), rs.getString("plan_rev_id"),
                TestOutcome.valueOf(rs.getString("outcome")), rs.getInt("flaky_flag") == 1, rs.getString("last_run_id"),
                rs.getLong("publish_seq"), UtcTime.read(rs, "result_at"));
    }

    private static Summary summaryRow(ResultSet rs, int n) throws SQLException {
        return new Summary(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                rs.getInt(7), rs.getInt(8), rs.getLong(9));
    }
}
