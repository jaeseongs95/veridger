// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * Test runs, their results, per-milestone latest case states, and eager milestone summaries. The files of an open run that hold
 * the same case are merged into one result ({@link #addShard}); a run that is no longer open takes no result. When a run is
 * published, {@code test_case_state} moves forward only for cases currently linked to the milestone and not written by a
 * later {@code publish_seq}, and all standing queries enforce {@code publish_seq > test_case_milestone.linked_seq} so
 * unlinking and relinking a case never revives stale pre-relink results.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class TestRunRepository {

    /** One run. */
    public record Run(String id, String projectId, String milestoneId, @Positive long runNo, String runKey,
            String paramsSha256, @Nullable String environment, TestRunSource source, @Nullable String ciSubject,
            @Nullable String ciRef, @Nullable String ciCommit, @Positive int expectedShards, TestRunState state,
            @Nullable Long publishSeq, @PositiveOrZero int pass, @PositiveOrZero int fail, @PositiveOrZero int error,
            @PositiveOrZero int skip, @PositiveOrZero int flaky, String createdBy, Instant createdAt,
            @Nullable Instant publishedAt, @PositiveOrZero long version) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            boolean published = state == TestRunState.PUBLISHED;
            return new Inconsistencies()
                    .when(published == (publishSeq == null), "publish_seq", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, "PUBLISHED")
                    .when(published == (publishedAt == null), "published_at", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, "PUBLISHED")
                    .list();
        }
    }

    /** One result of a run, as it is stored. */
    public record Result(String caseId, int shardNo, TestOutcome outcome, boolean flaky, int attempts,
            @Nullable Long durationMs, @Nullable String message) {
    }

    /**
     * The groups of the results of a run, the gravest first; a pass on a retry stands before the other passes. The order of the
     * constants is the rank that {@code GRAVITY} gives a row.
     */
    public enum ResultGroup {
        ERROR, FAIL, SKIP, FLAKY, PASS;

        /** The group of a result. */
        public static ResultGroup of(Result result) {
            return switch (result.outcome()) {
                case ERROR -> ERROR;
                case FAIL -> FAIL;
                case SKIP -> SKIP;
                case PASS -> result.flaky() ? FLAKY : PASS;
            };
        }
    }

    /** The result of one case in a file of a run, with the parts that its test method gave. */
    public record CaseResult(String caseId, @Valid TestCaseResult result) {
    }

    /** Where a case of a milestone stands: its latest published result and the publication that wrote it. */
    public record CaseState(String caseId, TestOutcome outcome, boolean flaky, String lastRunId,
            long publishSeq, Instant resultAt) {
    }

    /** The eager 1:1 counts, publication sequence, and lock version of a milestone. */
    public record Summary(String projectId, String milestoneId, @PositiveOrZero int members, @PositiveOrZero int pass,
            @PositiveOrZero int fail, @PositiveOrZero int notRun, @PositiveOrZero long publishSeq,
            @PositiveOrZero long version) {
    }

    /*
     * The checks and lookups of one case below are scalar subqueries or laterals with a row limit: PostgreSQL does not fold them
     * into a join, so each is a lookup by the whole primary key. A table that was just filled has no statistics of its columns,
     * the planner takes the rows of one milestone there for a single one, and a join of it reads all of them for every case.
     */

    /** The case of the row {@code %s} is linked to the milestone now. */
    private static final String LINKED_CASE = "(SELECT tcm.disabled_flag FROM test_case_milestone tcm "
            + "WHERE tcm.project_id = :project AND tcm.milestone_id = :milestone AND tcm.case_id = %s.case_id) IS NOT NULL";

    /**
     * The result {@code r} is not a skip. A skipped case was not run, so its result says nothing about it: it moves no state and
     * takes no place in the window of the latest results.
     */
    private static final String NOT_SKIPPED = "r.outcome <> '%s'".formatted(TestOutcome.SKIP.name());

    private static final String RUN_COLUMNS = "id, project_id, milestone_id, run_no, run_key, params_sha256, "
            + "environment, source, ci_subject, ci_ref, ci_commit, expected_shards, state, publish_seq, pass_count, "
            + "fail_count, error_count, skip_count, flaky_count, created_by, created_at, published_at, version";

    /** {@link #RUN_COLUMNS} qualified with the alias {@code u} that the joined queries give {@code test_run}. */
    private static final String RUN_COLUMNS_OF_U = "u.id, u.project_id, u.milestone_id, u.run_no, u.run_key, u.params_sha256, "
            + "u.environment, u.source, u.ci_subject, u.ci_ref, u.ci_commit, u.expected_shards, u.state, u.publish_seq, "
            + "u.pass_count, u.fail_count, u.error_count, u.skip_count, u.flaky_count, u.created_by, u.created_at, "
            + "u.published_at, u.version";

    /*
     * The two statements of {@link #stateCounts}: one reads the results of every run, the other the non_ci_ columns, which leave
     * out the runs of CI. They join the states of the milestone to its cases, which the planner does in one pass over each side.
     * A lookup of the state of each case (a lateral) read 46 times the buffers of the join on a table with statistics; the
     * statistics that a large first write lacks come from PlannerStatistics in the same transaction.
     */
    private static final String STATE_COUNTS_SELECT = "SELECT k.outcome, k.flaky_flag, k.flaky_pass_id, COUNT(*) FROM (SELECT ";
    private static final String STATE_COUNTS_JOIN = "AS flaky_pass_id FROM test_case_milestone tcm "
            + "JOIN test_case c ON c.id = tcm.case_id LEFT JOIN test_case_state s ON s.project_id = tcm.project_id "
            + "AND s.milestone_id = tcm.milestone_id AND s.case_id = tcm.case_id AND ";
    private static final String STATE_COUNTS_WHERE = " > tcm.linked_seq WHERE tcm.project_id = :project "
            + "AND tcm.milestone_id = :milestone AND tcm.disabled_flag = 0 AND c.state = :activeState) k "
            + "GROUP BY k.outcome, k.flaky_flag, k.flaky_pass_id";
    private static final String STATE_COUNTS = STATE_COUNTS_SELECT + "s.outcome AS outcome, s.flaky_flag AS flaky_flag, "
            + "CASE WHEN s.flaky_flag = 1 AND s.outcome = :passOutcome THEN tcm.case_id END " + STATE_COUNTS_JOIN
            + "s.publish_seq" + STATE_COUNTS_WHERE;
    private static final String NON_CI_STATE_COUNTS = STATE_COUNTS_SELECT
            + "s.non_ci_outcome AS outcome, s.non_ci_flaky_flag AS flaky_flag, "
            + "CASE WHEN s.non_ci_flaky_flag = 1 AND s.non_ci_outcome = :passOutcome THEN tcm.case_id END " + STATE_COUNTS_JOIN
            + "s.non_ci_publish_seq" + STATE_COUNTS_WHERE;
    /*
     * The active, enabled cases of some milestones that may be unmet: no counted result, one that is no pass, or a pass on a
     * retry, which the window of the newest results judges. The state of a case is a scalar lookup as in STATE_COUNTS.
     */
    private static final String UNMET_CANDIDATES = "SELECT tcm.milestone_id, tcm.case_id FROM test_case_milestone tcm "
            + "LEFT JOIN test_case_state s ON s.project_id = tcm.project_id AND s.milestone_id = tcm.milestone_id "
            + "AND s.case_id = tcm.case_id AND %1$s > tcm.linked_seq "
            + "WHERE tcm.project_id = :project AND tcm.milestone_id IN (:milestones) AND tcm.disabled_flag = 0 "
            + "AND (s.case_id IS NULL OR %2$s <> :passOutcome OR %3$s = 1) "
            + "AND (SELECT c.state FROM test_case c WHERE c.id = tcm.case_id) = :activeState";
    private static final String UNMET_OF_ALL_RUNS =
            UNMET_CANDIDATES.formatted("s.publish_seq", "s.outcome", "s.flaky_flag");
    private static final String UNMET_OF_NON_CI_RUNS =
            UNMET_CANDIDATES.formatted("s.non_ci_publish_seq", "s.non_ci_outcome", "s.non_ci_flaky_flag");

    /** Narrows the two statements to the cases that an issue or a task of the milestone asks for, each once. */
    private static final String ASKED_FOR = "AND c.state = :activeState AND EXISTS (SELECT 1 FROM test_scope_member tm "
            + "WHERE tm.milestone_id = tcm.milestone_id AND tm.case_id = tcm.case_id AND tm.project_id = tcm.project_id)";

    /** The rank of the group of a result {@code r}, as {@link ResultGroup} orders them. */
    private static final String GRAVITY = "CASE WHEN r.outcome = :errorOutcome THEN 0 WHEN r.outcome = :failOutcome THEN 1 "
            + "WHEN r.outcome = :skipOutcome THEN 2 WHEN r.flaky_flag = 1 THEN 3 ELSE 4 END";

    /**
     * The published runs that count for a linked case, all of them or without the CI runs. The two values are written into the text
     * and not bound: they are the predicates of the partial indexes of {@code test_run}, and a plan made without the bound values
     * could not use an index whose predicate it cannot prove.
     */
    private static final String PUBLISHED_RUN = "u.state = '%s'".formatted(TestRunState.PUBLISHED.name());
    private static final String PUBLISHED_NON_CI_RUN = "%s AND u.source <> '%s'".formatted(PUBLISHED_RUN, TestRunSource.CI.name());
    private static final String COUNTED_RUN = PUBLISHED_RUN + " AND u.publish_seq > tcm.linked_seq";
    private static final String COUNTED_NON_CI_RUN = PUBLISHED_NON_CI_RUN + " AND u.publish_seq > tcm.linked_seq";

    /**
     * How many of the newest counted runs of the milestone the first read of the flaky window looks into for each case, and how many
     * results of its own a case may have for them to be read instead of the runs behind the newest ones.
     */
    static final int RECENT_RUNS = 50;

    /**
     * The newest results of each case, found from the newest counted runs backwards until the window is full. The result of a run is
     * a lookup limited to its one row: the limit keeps the planner from reading all the results of the case for it.
     */
    private static final String FLAKY_RUNS = "SELECT u.id, u.publish_seq FROM test_run u "
            + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND %s ORDER BY u.publish_seq DESC";
    private static final String FLAKY_RUN_RESULT = "SELECT r.flaky_flag FROM test_result r "
            + "WHERE r.run_id = n.id AND r.case_id = tcm.case_id AND " + NOT_SKIPPED + " ORDER BY r.case_id";
    private static final String FLAKY_LINKED_PREFIX = "SELECT tcm.case_id, w.flaky_flag FROM test_case_milestone tcm "
            + "CROSS JOIN LATERAL (";
    private static final String FLAKY_LINKED_SUFFIX = ") w WHERE tcm.project_id = :project AND tcm.milestone_id = :milestone "
            + "AND tcm.case_id IN (:ids)";

    /**
     * The counted results of each case itself, at most as many as the limit, each with the publication of its run. The run is looked
     * up by its id alone, limited to that one row, and then compared: without the limit the planner reads all the runs of the
     * milestone for each result while the table has no statistics of them.
     */
    private static final String FLAKY_OWN_PREFIX = "SELECT tcm.case_id, o.flaky_flag, o.publish_seq FROM test_case_milestone tcm "
            + "CROSS JOIN LATERAL (";
    private static final String FLAKY_OWN_RUN = "SELECT u.project_id, u.milestone_id, u.state, u.source, u.publish_seq "
            + "FROM test_run u WHERE u.id = r.run_id ORDER BY u.id";
    private static final String FLAKY_OWN_RESULTS = "SELECT r.flaky_flag, u.publish_seq FROM test_result r CROSS JOIN LATERAL (%s) u "
            + "WHERE r.case_id = tcm.case_id AND u.project_id = tcm.project_id AND u.milestone_id = tcm.milestone_id AND %s "
            + "AND " + NOT_SKIPPED + " ORDER BY r.run_id DESC";
    private static final String FLAKY_OWN_SUFFIX = ") o WHERE tcm.project_id = :project AND tcm.milestone_id = :milestone "
            + "AND tcm.case_id IN (:ids)";

    /** The newest results of each earlier number of a case in the milestone. A retired number gets no more of them. */
    private static final String EARLIER_PREFIX = "SELECT c.id, o.flaky_flag, o.publish_seq FROM test_case c CROSS JOIN LATERAL (";
    private static final String EARLIER_RESULTS = "SELECT r.flaky_flag, u.publish_seq FROM test_result r "
            + "JOIN test_run u ON u.id = r.run_id WHERE r.case_id = c.id AND u.project_id = :project "
            + "AND u.milestone_id = :milestone AND %s AND " + NOT_SKIPPED + " ORDER BY u.publish_seq DESC";
    private static final String EARLIER_SUFFIX = ") o WHERE c.id IN (:ids)";

    /** The newest published result of each case up to a time, skips apart, with its run. */
    private static final String LAST_RESULTS = "SELECT * FROM (SELECT " + RUN_COLUMNS_OF_U
            + ", r.case_id, r.shard_no, r.outcome, r.flaky_flag, r.attempts, "
            + "r.duration_ms, r.message, ROW_NUMBER() OVER (PARTITION BY r.case_id ORDER BY u.published_at DESC, "
            + "u.run_no DESC) AS place_n FROM test_result r JOIN test_run u ON u.id = r.run_id "
            + "WHERE u.project_id = :project AND u.state = :published AND u.published_at <= :at "
            + "AND r.case_id IN (:ids) AND r.outcome <> :skipped%s) p WHERE p.place_n = 1";
    /**
     * The runs that are looked through first for the last results: a run holds most cases of its project, so the results of all
     * the runs before are read for the few cases only that the newest runs leave open.
     */
    private static final int NEWEST_RUNS = 3;

    private static final int BATCH = 1000;

    private static final List<String> SHARD_COLUMNS = List.of("run_id", "shard_no", "payload_sha256", "row_count",
            "uploaded_by", "created_at");

    /** The primary key of {@code test_run_shard}, its only unique key. */
    private static final List<String> SHARD_KEY = List.of("run_id", "shard_no");

    private static final List<String> SUMMARY_COLUMNS = List.of("project_id", "milestone_id", "member_count", "pass_count",
            "fail_count", "not_run_count", "publish_seq", "version");

    /** The primary key of {@code test_ms_summary}, its only unique key. */
    private static final List<String> SUMMARY_KEY = List.of("project_id", "milestone_id");

    /** Columns overwritten when {@link #putSummary} updates an existing summary ({@code version} bumps separately). */
    private static final List<String> SUMMARY_UPDATED = List.of("member_count", "pass_count", "fail_count",
            "not_run_count", "publish_seq");

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    public Optional<Run> runByKey(String project, String runKey) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project AND run_key = :key")
                .param("project", project).param("key", runKey).query((rs, _) -> runRow(rs)).optional();
    }

    public Optional<Run> run(String id) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM test_run WHERE id = :id").param("id", id)
                .query((rs, _) -> runRow(rs)).optional();
    }

    /** The runs of {@code ids}, by id; an id without a run is left out. */
    public Map<String, Run> runsAmong(Collection<String> ids) {
        Map<String, Run> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT " + RUN_COLUMNS + " FROM test_run WHERE id IN (:ids)").param("ids", chunk)
                    .query((rs, _) -> runRow(rs)).list().forEach(run -> out.put(run.id(), run));
        }
        return out;
    }

    /** The runs of a milestone, newest first, at most {@code limit}. */
    public List<Run> runs(String project, String milestone, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project "
                + "AND milestone_id = :milestone ORDER BY run_no DESC", ":row_count"))
                .param("project", project).param("milestone", milestone).param("row_count", limit)
                .query((rs, _) -> runRow(rs)).list();
    }

    /** The runs of a milestone, newest first, before {@code beforeNo} ({@link Long#MAX_VALUE}: from the newest). */
    public List<Run> runPage(String project, String milestone, long beforeNo, int limit) {
        return runPage(project, milestone, List.of(), List.of(), beforeNo, limit);
    }

    /**
     * Runs of a milestone (optionally filtered by state and source), newest first, before {@code beforeNo}
     * ({@link Long#MAX_VALUE} for the first page), at most {@code limit}.
     */
    public List<Run> runPage(String project, String milestone, List<TestRunState> states, List<TestRunSource> sources,
            long beforeNo, int limit) {
        String sql = "SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project "
                + "AND milestone_id = :milestone AND run_no < :before" + chosenRuns(states, sources) + " ORDER BY run_no DESC";
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")).param("project", project)
                .param("milestone", milestone).param("before", beforeNo).param("row_count", limit);
        return bindRuns(spec, states, sources).query((rs, _) -> runRow(rs)).list();
    }

    /** How many runs {@link #runPage} has for a milestone in all, with the same choices. */
    public long runCount(String project, String milestone, List<TestRunState> states, List<TestRunSource> sources) {
        var spec = jdbc.sql("SELECT COUNT(*) FROM test_run WHERE project_id = :project AND milestone_id = :milestone"
                + chosenRuns(states, sources)).param("project", project).param("milestone", milestone);
        return bindRuns(spec, states, sources).query(Long.class).single();
    }

    private static String chosenRuns(List<TestRunState> states, List<TestRunSource> sources) {
        return (states.isEmpty() ? "" : " AND state IN (:states)") + (sources.isEmpty() ? "" : " AND source IN (:sources)");
    }

    private static JdbcClient.StatementSpec bindRuns(JdbcClient.StatementSpec spec, List<TestRunState> states,
            List<TestRunSource> sources) {
        var bound = spec;
        if (!states.isEmpty()) {
            bound = bound.param("states", states.stream().map(TestRunState::name).toList());
        }
        if (!sources.isEmpty()) {
            bound = bound.param("sources", sources.stream().map(TestRunSource::name).toList());
        }
        return bound;
    }

    /** Writes a run as it begins. */
    public void insertRun(@Valid Run r) {
        Instant publishedAt = r.publishedAt();
        jdbc.sql("INSERT INTO test_run (" + RUN_COLUMNS + ") VALUES (:id, :project, :milestone, :no, :key, :params, "
                + ":environment, :source, :subject, :ref, :commitSha, :shards, :state, :seq, :pass, :fail, :error, :skip, "
                + ":flaky, :by, :at, :published, :version)")
                .param("id", r.id()).param("project", r.projectId()).param("milestone", r.milestoneId())
                .param("no", r.runNo()).param("key", r.runKey())
                .param("params", r.paramsSha256()).param("environment", r.environment())
                .param("source", r.source().name()).param("subject", r.ciSubject()).param("ref", r.ciRef())
                .param("commitSha", r.ciCommit()).param("shards", r.expectedShards()).param("state", r.state().name())
                .param("seq", r.publishSeq(), Types.BIGINT).param("pass", r.pass()).param("fail", r.fail())
                .param("error", r.error()).param("skip", r.skip()).param("flaky", r.flaky()).param("by", r.createdBy())
                .param("at", UtcTime.toDb(r.createdAt()))
                .param("published", publishedAt == null ? null : UtcTime.toDb(publishedAt), Types.TIMESTAMP)
                .param("version", r.version()).update();
    }

    /** A recorded shard of a run: the SHA-256 of its rows and their count. */
    public record Shard(@Positive int shardNo, String payloadSha256, @PositiveOrZero int rowCount) {
    }

    /** The recorded shards of a run, in their order. */
    public List<Shard> shardsOf(String runId) {
        return jdbc.sql("SELECT shard_no, payload_sha256, row_count FROM test_run_shard WHERE run_id = :run ORDER BY shard_no")
                .param("run", runId).query((rs, _) -> new Shard(rs.getInt(1), rs.getString(2), rs.getInt(3))).list();
    }

    /** Records a shard of a run; false when the shard was already recorded (a resend). */
    public boolean insertShard(String runId, @Positive int shardNo, String payloadSha256, @PositiveOrZero int rows,
            String uploadedBy, Instant at) {
        return sqlBuilder.generateInsertUnlessKey("test_run_shard", SHARD_COLUMNS, SHARD_KEY).insert(jdbc, statement -> statement
                .param("run_id", runId).param("shard_no", shardNo).param("payload_sha256", payloadSha256)
                .param("row_count", rows).param("uploaded_by", uploadedBy).param("created_at", UtcTime.toDb(at)));
    }

    /**
     * Records a shard of an open run with its results, merged with the results of the same cases that the run holds already
     * ({@link TestCaseResult#mergedWith}). The run is held first, so two shards of one run are added one after the other and give
     * the same results in either order. The version of the run moves on, so a caller that seals or publishes the run reads it again.
     *
     * @return false when a shard of that number was recorded already (a resend); nothing is merged then
     * @throws IllegalStateException when the run is not open
     */
    public boolean addShard(String runId, @Valid Shard shard, List<@Valid CaseResult> results, String uploadedBy, Instant at) {
        // the version of the run moves on with each shard, and the row stays held until the transaction ends
        int held = jdbc.sql("UPDATE test_run SET version = version + 1 WHERE id = :id AND state = :open")
                .param("id", runId).param("open", TestRunState.OPEN.name()).update();
        if (held != 1) {
            throw new IllegalStateException("only an open run takes results: " + runId);
        }
        if (!insertShard(runId, shard.shardNo(), shard.payloadSha256(), shard.rowCount(), uploadedBy, at)) {
            return false;
        }
        Map<String, TestCaseResult> merged = new TreeMap<>();
        results.forEach(r -> merged.merge(r.caseId(), r.result(), TestCaseResult::mergedWith));
        Map<String, TestCaseResult> stored = resultsAmong(runId, merged.keySet());
        stored.forEach((caseId, before) -> merged.computeIfPresent(caseId, (_, added) -> before.mergedWith(added)));
        insertMerged(runId, shard.shardNo(),
                merged.entrySet().stream().filter(e -> !stored.containsKey(e.getKey())).toList());
        updateMerged(runId, shard.shardNo(),
                merged.entrySet().stream().filter(e -> stored.containsKey(e.getKey())).toList());
        for (List<String> chunk : InLists.chunks(stored.keySet())) {
            jdbc.sql("DELETE FROM test_result_part WHERE run_id = :run AND case_id IN (:ids)")
                    .param("run", runId).param("ids", chunk).update();
        }
        insertParts(runId, merged);
        return true;
    }

    private void insertMerged(String runId, int shardNo, List<Map.Entry<String, TestCaseResult>> rows) {
        batchJdbc.batchUpdate("INSERT INTO test_result (outcome, flaky_flag, attempts, duration_ms, message, part_count, shard_no, "
                + "run_id, case_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", rows, BATCH, (ps, row) -> {
                    bindResult(ps, row.getValue());
                    ps.setInt(7, shardNo);
                    ps.setString(8, runId);
                    ps.setString(9, row.getKey());
                });
    }

    /** Writes the merged results over the stored ones; a merged result names the lowest of its shards. */
    private void updateMerged(String runId, int shardNo, List<Map.Entry<String, TestCaseResult>> rows) {
        batchJdbc.batchUpdate("UPDATE test_result SET outcome = ?, flaky_flag = ?, attempts = ?, duration_ms = ?, message = ?, "
                + "part_count = ?, shard_no = CASE WHEN shard_no > ? THEN ? ELSE shard_no END WHERE run_id = ? AND case_id = ?",
                rows, BATCH, (ps, row) -> {
                    bindResult(ps, row.getValue());
                    ps.setInt(7, shardNo);
                    ps.setInt(8, shardNo);
                    ps.setString(9, runId);
                    ps.setString(10, row.getKey());
                });
    }

    /** Binds the first six columns of a merged result: the outcome, the flakiness, the attempts, the time, the message, the parts. */
    private static void bindResult(PreparedStatement ps, TestCaseResult result) throws SQLException {
        ps.setString(1, result.outcome().name());
        ps.setInt(2, result.flaky() ? 1 : 0);
        ps.setInt(3, result.attempts());
        ps.setObject(4, result.durationMs(), Types.BIGINT);
        ps.setString(5, result.message());
        ps.setInt(6, result.partCount());
    }

    /** One row of {@code test_result_part}. */
    private record PartRow(String caseId, TestResultPart part) {
    }

    private void insertParts(String runId, Map<String, TestCaseResult> results) {
        List<PartRow> rows = results.entrySet().stream().filter(e -> !isPlain(e.getValue()))
                .flatMap(e -> e.getValue().parts().stream().map(part -> new PartRow(e.getKey(), part))).toList();
        batchJdbc.batchUpdate("INSERT INTO test_result_part (run_id, case_id, part_hash, variant, part_name, outcome, flaky_flag, "
                + "duration_ms, message) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", rows, BATCH, (ps, row) -> {
                    TestResultPart part = row.part();
                    ps.setString(1, runId);
                    ps.setString(2, row.caseId());
                    ps.setString(3, part.key());
                    ps.setString(4, part.variant());
                    ps.setString(5, part.name());
                    ps.setString(6, part.outcome().name());
                    ps.setInt(7, part.flaky() ? 1 : 0);
                    ps.setObject(8, part.durationMs(), Types.BIGINT);
                    ps.setString(9, part.message());
                });
    }

    /** Whether a result is that of its one part, which has neither a variant nor a name: the row of the case says it all. */
    private static boolean isPlain(TestCaseResult result) {
        TestResultPart first = result.parts().getFirst();
        return result.partCount() == 1 && first.variant() == null && first.name() == null;
    }

    /**
     * The results of the cases of a run with their parts, by case, the gravest part first. A result without stored parts (one of
     * an earlier release, or of a method that gave one result) has one part, which is the result itself.
     */
    public Map<String, TestCaseResult> resultsAmong(String runId, Collection<String> caseIds) {
        Map<String, TestCaseResult> out = new TreeMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            Map<String, List<TestResultPart>> parts = jdbc.sql("SELECT case_id, variant, part_name, outcome, flaky_flag, "
                    + "duration_ms, message FROM test_result_part WHERE run_id = :run AND case_id IN (:ids)")
                    .param("run", runId).param("ids", chunk)
                    .query((rs, _) -> new PartRow(rs.getString("case_id"), new TestResultPart(rs.getString("variant"),
                            rs.getString("part_name"), TestOutcome.valueOf(rs.getString("outcome")),
                            rs.getInt("flaky_flag") == 1, rs.getObject("duration_ms", Long.class), rs.getString("message"))))
                    .list().stream().collect(Collectors.groupingBy(PartRow::caseId,
                            Collectors.mapping(PartRow::part, Collectors.toList())));
            jdbc.sql("SELECT case_id, outcome, flaky_flag, attempts, duration_ms, message, part_count FROM test_result "
                    + "WHERE run_id = :run AND case_id IN (:ids)").param("run", runId).param("ids", chunk)
                    .query((rs, _) -> new CaseResult(rs.getString("case_id"),
                            storedResult(rs, parts.getOrDefault(rs.getString("case_id"), List.of()))))
                    .list().forEach(r -> out.put(r.caseId(), r.result()));
        }
        return out;
    }

    private static TestCaseResult storedResult(ResultSet rs, List<TestResultPart> parts) throws SQLException {
        TestOutcome outcome = TestOutcome.valueOf(rs.getString("outcome"));
        boolean flaky = rs.getInt("flaky_flag") == 1;
        int attempts = rs.getInt("attempts");
        Long durationMs = rs.getObject("duration_ms", Long.class);
        String message = rs.getString("message");
        return parts.isEmpty() ? TestCaseResult.single(null, outcome, flaky, attempts, durationMs, message)
                : new TestCaseResult(outcome, flaky, attempts, durationMs, message, rs.getInt("part_count"), parts);
    }

    /** The results of a run, in the order of the case. */
    public List<Result> results(String runId) {
        return jdbc.sql("SELECT case_id, shard_no, outcome, flaky_flag, attempts, duration_ms, message FROM test_result "
                + "WHERE run_id = :run ORDER BY case_id")
                .param("run", runId).query((rs, _) -> resultRow(rs)).list();
    }

    /** The results of a run in the order of the case numbers after {@code afterCase}, at most {@code limit}. */
    public List<Result> resultPage(String runId, String afterCase, boolean unmetOnly, int limit) {
        Map<String, Object> params = new HashMap<>(CaseNumbers.startingAfter(afterCase));
        return resultRows(matchingResults(runId, unmetOnly, List.of(), null, params) + "AND " + CaseNumbers.AFTER
                + CaseNumbers.ORDER, params, limit);
    }

    /**
     * The results of a run from the group that needs work most on, each group in the order of the case numbers, after the case
     * {@code afterCase} of {@code afterGroup} (the first page: {@link ResultGroup#ERROR} and the empty text), optionally filtered
     * to non-PASS ({@code unmetOnly}), to {@code outcomes} (none: every one), or to a substring ({@code containsText}) matching
     * case id, title or purpose.
     */
    public List<Result> gravestResultPage(String runId, ResultGroup afterGroup, String afterCase, boolean unmetOnly,
            List<TestOutcome> outcomes, @Nullable String containsText, int limit) {
        Map<String, Object> params = new HashMap<>(CaseNumbers.startingAfter(afterCase));
        params.put("afterGroup", afterGroup.ordinal());
        params.put("errorOutcome", TestOutcome.ERROR.name());
        params.put("failOutcome", TestOutcome.FAIL.name());
        params.put("skipOutcome", TestOutcome.SKIP.name());
        String matching = matchingResults(runId, unmetOnly, outcomes, containsText, params);
        return resultRows(matching + "AND (" + GRAVITY + " > :afterGroup OR (" + GRAVITY + " = :afterGroup AND "
                + CaseNumbers.AFTER + ")) ORDER BY " + GRAVITY + ", c.kind_code, c.kind_seq", params, limit);
    }

    private List<Result> resultRows(String fromAndOrder, Map<String, Object> params, int limit) {
        String sql = "SELECT r.case_id, r.shard_no, r.outcome, r.flaky_flag, r.attempts, r.duration_ms, r.message " + fromAndOrder;
        return jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")).params(params).param("row_count", limit)
                .query((rs, _) -> resultRow(rs)).list();
    }

    /** How many results {@link #gravestResultPage} has for a run in all, with the same choices. */
    public long resultCount(String runId, boolean unmetOnly, List<TestOutcome> outcomes, @Nullable String containsText) {
        Map<String, Object> params = new HashMap<>();
        String sql = "SELECT COUNT(*) " + matchingResults(runId, unmetOnly, outcomes, containsText, params);
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    /** The results of a run that the choices match, from {@code FROM} on; fills {@code params}. */
    private static String matchingResults(String runId, boolean unmetOnly, List<TestOutcome> outcomes,
            @Nullable String containsText, Map<String, Object> params) {
        // the project of the run is read once and first, so the cases come in the order of their index
        StringBuilder sql = new StringBuilder("FROM test_result r JOIN test_case c ON c.id = r.case_id "
                + "AND c.project_id = (SELECT n.project_id FROM test_run n WHERE n.id = :run) WHERE r.run_id = :run ");
        params.put("run", runId);
        if (unmetOnly) {
            sql.append("AND r.outcome <> :passed ");
            params.put("passed", TestOutcome.PASS.name());
        }
        if (!outcomes.isEmpty()) {
            sql.append("AND r.outcome IN (:outcomes) ");
            params.put("outcomes", outcomes.stream().map(TestOutcome::name).toList());
        }
        if (containsText != null) {
            sql.append("AND (LOWER(c.id) LIKE LOWER(:contains) ESCAPE '\\'"
                    + " OR LOWER(c.title) LIKE LOWER(:contains) ESCAPE '\\'"
                    + " OR LOWER(c.purpose) LIKE LOWER(:contains) ESCAPE '\\') ");
            params.put("contains", LikePattern.contains(containsText));
        }
        return sql.toString();
    }

    /** Publishes a run guarded by optimistic version and non-PUBLISHED state. */
    public void publish(@Valid Run read, long publishSeq, @PositiveOrZero int pass, @PositiveOrZero int fail,
            @PositiveOrZero int error, @PositiveOrZero int skip, @PositiveOrZero int flaky, Instant at) {
        int updated = jdbc.sql("UPDATE test_run SET state = :published, publish_seq = :seq, published_at = :at, "
                + "pass_count = :pass, fail_count = :fail, error_count = :error, skip_count = :skip, flaky_count = :flaky, "
                + "version = version + 1 WHERE id = :id AND version = :version AND state <> :published")
                .param("published", TestRunState.PUBLISHED.name())
                .param("seq", publishSeq).param("at", UtcTime.toDb(at)).param("pass", pass).param("fail", fail)
                .param("error", error).param("skip", skip).param("flaky", flaky).param("id", read.id())
                .param("version", read.version()).update();
        if (updated != 1) {
            throw new IllegalStateException("the run changed under its project lock: " + read.id());
        }
    }

    /**
     * Gives the latest state of each case in a milestone to the number that the case has from now on. The results keep the number
     * they were reported for, and {@link #flakyInWindow} reads them from there.
     *
     * @param newIds the new number of each case by the one it had
     */
    public void renumberCaseStates(String project, String milestone, Map<String, String> newIds) {
        batchJdbc.batchUpdate("UPDATE test_case_state SET case_id = ? WHERE project_id = ? AND milestone_id = ? AND case_id = ?",
                List.copyOf(newIds.entrySet()), BATCH, (ps, ids) -> {
                    ps.setString(1, ids.getValue());
                    ps.setString(2, project);
                    ps.setString(3, milestone);
                    ps.setString(4, ids.getKey());
                });
    }

    /** Deletes the latest-state rows of cases that are unlinked from a milestone. */
    public void deleteCaseStates(String project, String milestone, Collection<String> caseIds) {
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("DELETE FROM test_case_state WHERE project_id = :project AND milestone_id = :milestone "
                    + "AND case_id IN (:ids)")
                    .param("project", project).param("milestone", milestone).param("ids", chunk).update();
        }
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
                .param("run", runId).query(rs -> {
                    int count = rs.getInt(3);
                    counts[TestOutcome.valueOf(rs.getString(1)).ordinal()] += count;
                    if (rs.getInt(2) == 1) {
                        counts[4] += count;
                    }
                });
        return new Tally(counts[TestOutcome.PASS.ordinal()], counts[TestOutcome.FAIL.ordinal()],
                counts[TestOutcome.ERROR.ordinal()], counts[TestOutcome.SKIP.ordinal()], counts[4]);
    }

    /**
     * The first case with a result in the run that is not active, not linked to the milestone or switched off there. The ids of
     * the results are read first, then only the links and the cases of those ids, a chunk at a time, so the milestone and the
     * catalog are never read whole.
     */
    public Optional<String> caseNotInMilestone(String project, String milestone, String runId) {
        for (List<String> chunk : InLists.chunks(caseIdsOf(runId), 2)) {
            Set<String> held = new HashSet<>(jdbc.sql("SELECT tcm.case_id FROM test_case_milestone tcm "
                    + "JOIN test_case c ON c.id = tcm.case_id WHERE tcm.project_id = :project AND tcm.milestone_id = :milestone "
                    + "AND tcm.case_id IN (:ids) AND tcm.disabled_flag = 0 AND c.id IN (:ids) AND c.state = :active")
                    .param("project", project).param("milestone", milestone).param("ids", chunk)
                    .param("active", TestCaseState.ACTIVE.name()).query((rs, _) -> rs.getString(1)).list());
            Optional<String> missing = chunk.stream().filter(id -> !held.contains(id)).findFirst();
            if (missing.isPresent()) {
                return missing;
            }
        }
        return Optional.empty();
    }

    /** The cases that have a result in the run, in their order. */
    private List<String> caseIdsOf(String runId) {
        return jdbc.sql("SELECT case_id FROM test_result WHERE run_id = :run ORDER BY case_id")
                .param("run", runId).query((rs, _) -> rs.getString(1)).list();
    }

    /** The cases of the results of a run that were not skipped. */
    private List<String> countedCaseIdsOf(String runId) {
        return jdbc.sql("SELECT r.case_id FROM test_result r WHERE r.run_id = :run AND r.outcome <> :skipped ORDER BY r.case_id")
                .param("run", runId).param("skipped", TestOutcome.SKIP.name()).query((rs, _) -> rs.getString(1)).list();
    }

    /** How many shards of a run are recorded. */
    public int shards(String runId) {
        return jdbc.sql("SELECT COUNT(*) FROM test_run_shard WHERE run_id = :run").param("run", runId).query(Integer.class)
                .single();
    }

    /** Moves an unpublished run to another non-PUBLISHED state, guarded by version. */
    public boolean move(@Valid Run read, TestRunState to, @Positive int expectedShards) {
        if (to == TestRunState.PUBLISHED) {
            throw new IllegalArgumentException("a run is published by publish");
        }
        return jdbc.sql("UPDATE test_run SET state = :state, expected_shards = :shards, version = version + 1 "
                + "WHERE id = :id AND version = :version AND state <> :published")
                .param("published", TestRunState.PUBLISHED.name())
                .param("state", to.name()).param("shards", expectedShards).param("id", read.id())
                .param("version", read.version()).update() == 1;
    }

    /** Reopens a refused or abandoned run with no shards. */
    public boolean reopen(@Valid Run read, String paramsSha256, @Nullable String environment) {
        if (read.state() != TestRunState.FAILED_IMPORT && read.state() != TestRunState.ABANDONED) {
            throw new IllegalArgumentException("only a refused or abandoned run opens again: " + read.id());
        }
        return jdbc.sql("UPDATE test_run SET state = :open, params_sha256 = :params, "
                + "environment = :environment, expected_shards = 1, version = version + 1 WHERE id = :id AND version = :version "
                + "AND NOT EXISTS (SELECT 1 FROM test_run_shard s WHERE s.run_id = :id)")
                .param("open", TestRunState.OPEN.name()).param("params", paramsSha256)
                .param("environment", environment, Types.VARCHAR)
                .param("id", read.id()).param("version", read.version()).update() == 1;
    }

    /**
     * Moves {@code test_case_state} forward from the results of the run. Only cases that are STILL linked to the milestone take
     * part, so a case that was unlinked mid-upload leaves no orphaned state row, and the state of a later publication stays. A run
     * of CI leaves the {@code non_ci_} columns as they are. A skipped result leaves the state of its case as it is. The states are
     * updated a chunk of the cases of the run at a time, so the statement reads the states of those cases and not every state of
     * the milestone.
     */
    public void applyRun(String project, String milestone, @Valid Run run, long publishSeq, Instant at) {
        java.time.LocalDateTime when = Objects.requireNonNull(UtcTime.toDb(at));
        boolean nonCi = run.source() != TestRunSource.CI;
        for (List<String> chunk : InLists.chunks(countedCaseIdsOf(run.id()))) {
            jdbc.sql(updateStates(nonCi)).param("run", run.id()).param("seq", publishSeq).param("at", when)
                    .param("project", project).param("milestone", milestone).param("ids", chunk).update();
        }
        int added = jdbc.sql(insertStates(nonCi)).param("run", run.id()).param("seq", publishSeq).param("at", when)
                .param("project", project).param("milestone", milestone).update();
        // the first run of a large milestone writes a state row for each case, which the standings read next
        PlannerStatistics.refreshAfter(jdbc, PlannerStatistics.Table.TEST_CASE_STATE, added);
    }

    private static String updateStates(boolean nonCi) {
        return "UPDATE test_case_state SET (outcome, flaky_flag" + (nonCi ? ", non_ci_outcome, non_ci_flaky_flag" : "")
                + ") = (SELECT r.outcome, r.flaky_flag" + (nonCi ? ", r.outcome, r.flaky_flag" : "")
                + " FROM test_result r WHERE r.run_id = :run AND r.case_id = test_case_state.case_id), "
                + "last_run_id = :run, publish_seq = :seq, result_at = :at"
                + (nonCi ? ", non_ci_run_id = :run, non_ci_publish_seq = :seq, non_ci_result_at = :at" : "")
                + " WHERE project_id = :project AND milestone_id = :milestone AND publish_seq < :seq "
                + "AND case_id IN (:ids) AND " + LINKED_CASE.formatted("test_case_state");
    }

    private static String insertStates(boolean nonCi) {
        return "INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, "
                + "result_at" + (nonCi ? ", non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at"
                        : "")
                + ") SELECT :project, :milestone, r.case_id, r.outcome, r.flaky_flag, :run, :seq, :at"
                + (nonCi ? ", r.outcome, r.flaky_flag, :run, :seq, :at" : "")
                + " FROM test_result r WHERE r.run_id = :run AND " + NOT_SKIPPED + " AND " + LINKED_CASE.formatted("r")
                + " AND (SELECT s.publish_seq FROM test_case_state s WHERE s.project_id = :project "
                + "AND s.milestone_id = :milestone AND s.case_id = r.case_id) IS NULL";
    }

    /** Runs that are still OPEN or SEALED and began before {@code before}, oldest first. */
    public List<Run> unfinishedBefore(Instant before, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS + " FROM test_run WHERE state IN (:unfinished) "
                + "AND created_at < :before ORDER BY created_at, id", ":row_count"))
                .param("unfinished", List.of(TestRunState.OPEN.name(), TestRunState.SEALED.name()))
                .param("before", UtcTime.toDb(before)).param("row_count", limit).query((rs, _) -> runRow(rs)).list();
    }

    /** Counted states of cases linked to a milestone whose result was published after {@code linked_seq}. */
    public Map<String, CaseState> countedStates(String project, String milestone) {
        return countedStates(project, milestone, true);
    }

    /**
     * Counted states of cases linked to a milestone whose result was published after {@code linked_seq}. When
     * {@code includeCi} is {@code false}, CI-sourced runs are excluded for {@code test_ci_gate=N} projects.
     */
    public Map<String, CaseState> countedStates(String project, String milestone, boolean includeCi) {
        Map<String, CaseState> out = new HashMap<>();
        if (includeCi) {
            jdbc.sql("SELECT s.case_id, s.outcome, s.flaky_flag, s.last_run_id, s.publish_seq, s.result_at "
                    + "FROM test_case_state s JOIN test_case_milestone tcm ON tcm.project_id = s.project_id "
                    + "AND tcm.milestone_id = s.milestone_id AND tcm.case_id = s.case_id "
                    + "WHERE s.project_id = :project AND s.milestone_id = :milestone AND s.publish_seq > tcm.linked_seq")
                    .param("project", project).param("milestone", milestone)
                    .query((rs, _) -> stateRow(rs)).list().forEach(s -> out.put(s.caseId(), s));
            return out;
        }
        jdbc.sql("SELECT s.case_id, s.non_ci_outcome AS outcome, s.non_ci_flaky_flag AS flaky_flag, "
                + "s.non_ci_run_id AS last_run_id, s.non_ci_publish_seq AS publish_seq, s.non_ci_result_at AS result_at "
                + "FROM test_case_state s JOIN test_case_milestone tcm ON tcm.project_id = s.project_id "
                + "AND tcm.milestone_id = s.milestone_id AND tcm.case_id = s.case_id "
                + "WHERE s.project_id = :project AND s.milestone_id = :milestone "
                + "AND s.non_ci_publish_seq IS NOT NULL AND s.non_ci_publish_seq > tcm.linked_seq")
                .param("project", project).param("milestone", milestone)
                .query((rs, _) -> stateRow(rs)).list().forEach(s -> out.put(s.caseId(), s));
        return out;
    }

    /**
     * The active, enabled cases of a milestone that have the same counted result. A pass on a retry has a row of its own with its
     * id, as the newest results of the case decide how it stands; every other row holds no id.
     */
    public record StateCount(@Nullable TestOutcome outcome, boolean flaky, @Nullable String flakyPassId, int cases) {
    }

    /**
     * The active, enabled cases of a milestone counted by their result, read by the rule of {@link #countedStates}: a case without
     * a counted result has no outcome. The database counts them, so a row comes back for each result and each pass on a retry, not
     * for each case.
     */
    public List<StateCount> stateCounts(String project, String milestone, boolean includeCi) {
        return stateCounts(includeCi ? STATE_COUNTS : NON_CI_STATE_COUNTS, project, milestone);
    }

    /** As {@link #stateCounts}, of only the cases that are in the test scope of an issue or a task of the milestone. */
    public List<StateCount> scopedStateCounts(String project, String milestone, boolean includeCi) {
        return stateCounts((includeCi ? STATE_COUNTS : NON_CI_STATE_COUNTS).replace("AND c.state = :activeState", ASKED_FOR), project,
                milestone);
    }

    private List<StateCount> stateCounts(String sql, String project, String milestone) {
        return jdbc.sql(sql)
                .param("project", project).param("milestone", milestone).param("passOutcome", TestOutcome.PASS.name())
                .param("activeState", TestCaseState.ACTIVE.token()).query((rs, _) -> {
                    String found = rs.getString(1);
                    return new StateCount(found == null ? null : TestOutcome.valueOf(found), rs.getInt(2) == 1, rs.getString(3),
                            rs.getInt(4));
                }).list();
    }

    /**
     * The cases that may be unmet in each of these milestones, by milestone: a superset of the unmet ones, as a pass on a retry
     * is among them. The runs of CI are left out when {@code includeCi} is {@code false}.
     */
    public Map<String, List<String>> unmetCandidates(String project, Collection<String> milestoneIds, boolean includeCi) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (List<String> milestones : InLists.chunks(milestoneIds)) {
            jdbc.sql(includeCi ? UNMET_OF_ALL_RUNS : UNMET_OF_NON_CI_RUNS).param("project", project)
                    .param("milestones", milestones).param("passOutcome", TestOutcome.PASS.name())
                    .param("activeState", TestCaseState.ACTIVE.token())
                    .query(rs -> {
                        out.computeIfAbsent(rs.getString(1), _ -> new ArrayList<>()).add(rs.getString(2));
                    });
        }
        return out;
    }

    /** Counted states for only {@code caseIds}, honoring {@code publish_seq > linked_seq}. */
    public Map<String, CaseState> countedStatesAmong(String project, String milestone, Collection<String> caseIds) {
        return countedStatesAmong(project, milestone, caseIds, true);
    }

    /** Variant of {@link #countedStatesAmong} excluding the runs of CI when {@code includeCi} is {@code false}. */
    public Map<String, CaseState> countedStatesAmong(String project, String milestone, Collection<String> caseIds,
            boolean includeCi) {
        // the ids narrow both tables: the planner does not carry an IN list from one side of the join to the other
        Map<String, CaseState> out = new HashMap<>();
        if (includeCi) {
            for (List<String> chunk : InLists.chunks(caseIds, 2)) {
                jdbc.sql("SELECT s.case_id, s.outcome, s.flaky_flag, s.last_run_id, s.publish_seq, s.result_at "
                        + "FROM test_case_state s JOIN test_case_milestone tcm ON tcm.project_id = s.project_id "
                        + "AND tcm.milestone_id = s.milestone_id AND tcm.case_id = s.case_id "
                        + "WHERE s.project_id = :project AND s.milestone_id = :milestone "
                        + "AND s.publish_seq > tcm.linked_seq AND s.case_id IN (:ids) AND tcm.case_id IN (:ids)")
                        .param("project", project).param("milestone", milestone).param("ids", chunk)
                        .query((rs, _) -> stateRow(rs)).list().forEach(s -> out.put(s.caseId(), s));
            }
            return out;
        }
        for (List<String> chunk : InLists.chunks(caseIds, 2)) {
            jdbc.sql("SELECT s.case_id, s.non_ci_outcome AS outcome, s.non_ci_flaky_flag AS flaky_flag, "
                    + "s.non_ci_run_id AS last_run_id, s.non_ci_publish_seq AS publish_seq, s.non_ci_result_at AS result_at "
                    + "FROM test_case_state s JOIN test_case_milestone tcm ON tcm.project_id = s.project_id "
                    + "AND tcm.milestone_id = s.milestone_id AND tcm.case_id = s.case_id "
                    + "WHERE s.project_id = :project AND s.milestone_id = :milestone "
                    + "AND s.non_ci_publish_seq IS NOT NULL AND s.non_ci_publish_seq > tcm.linked_seq "
                    + "AND s.case_id IN (:ids) AND tcm.case_id IN (:ids)")
                    .param("project", project).param("milestone", milestone).param("ids", chunk)
                    .query((rs, _) -> stateRow(rs)).list().forEach(s -> out.put(s.caseId(), s));
        }
        return out;
    }

    private static final String STATES_OF_MILESTONES = "FROM test_case_state s JOIN test_case_milestone tcm "
            + "ON tcm.project_id = s.project_id AND tcm.milestone_id = s.milestone_id AND tcm.case_id = s.case_id "
            + "WHERE s.project_id = :project AND s.milestone_id IN (:milestones) AND tcm.milestone_id IN (:milestones) AND ";
    private static final String COUNTED_STATES_OF_MILESTONES = "SELECT s.milestone_id, s.case_id, "
            + "s.outcome, s.flaky_flag, s.last_run_id, s.publish_seq, s.result_at " + STATES_OF_MILESTONES
            + "s.publish_seq > tcm.linked_seq";
    private static final String COUNTED_NON_CI_STATES_OF_MILESTONES = "SELECT s.milestone_id, s.case_id, "
            + "s.non_ci_outcome AS outcome, s.non_ci_flaky_flag AS flaky_flag, s.non_ci_run_id AS last_run_id, "
            + "s.non_ci_publish_seq AS publish_seq, s.non_ci_result_at AS result_at " + STATES_OF_MILESTONES
            + "s.non_ci_publish_seq IS NOT NULL AND s.non_ci_publish_seq > tcm.linked_seq";
    private static final String AMONG_CASES = " AND s.case_id IN (:ids) AND tcm.case_id IN (:ids)";
    private static final String COUNTED_STATES_OF_CASES = COUNTED_STATES_OF_MILESTONES + AMONG_CASES;
    private static final String COUNTED_NON_CI_STATES_OF_CASES = COUNTED_NON_CI_STATES_OF_MILESTONES + AMONG_CASES;

    /** As {@link #countedStatesAmong} for several milestones at once: the states by milestone, then by case. */
    public Map<String, Map<String, CaseState>> countedStatesAmong(String project, Collection<String> milestoneIds,
            Collection<String> caseIds, boolean includeCi) {
        String ofMilestones = includeCi ? COUNTED_STATES_OF_MILESTONES : COUNTED_NON_CI_STATES_OF_MILESTONES;
        String ofCases = includeCi ? COUNTED_STATES_OF_CASES : COUNTED_NON_CI_STATES_OF_CASES;
        Map<String, Map<String, CaseState>> out = new HashMap<>();
        // each list is bound twice
        List<List<String>> chunks = InLists.chunks(caseIds, 4);
        for (List<String> milestones : InLists.chunks(milestoneIds, 4)) {
            if (chunks.size() > 1) {
                // more than one chunk of ids: the states of the milestones are read once and those of the asked cases kept
                Set<String> asked = new HashSet<>(caseIds);
                keepStates(jdbc.sql(ofMilestones).param("project", project).param("milestones", milestones), asked::contains, out);
                continue;
            }
            for (List<String> chunk : chunks) {
                keepStates(jdbc.sql(ofCases).param("project", project).param("milestones", milestones)
                        .param("ids", chunk), _ -> true, out);
            }
        }
        return out;
    }

    private static void keepStates(JdbcClient.StatementSpec statement, Predicate<String> asked,
            Map<String, Map<String, CaseState>> out) {
        statement.query((rs, _) -> Map.entry(rs.getString("milestone_id"), stateRow(rs))).list().stream()
                .filter(e -> asked.test(e.getValue().caseId()))
                .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new HashMap<>()).put(e.getValue().caseId(), e.getValue()));
    }

    /** Count of flaky passes among the latest {@code window} published results since {@code linked_seq}. */
    public Map<String, Integer> flakyInWindow(String project, String milestone, Collection<String> caseIds, int window) {
        return flakyInWindow(project, milestone, caseIds, window, true);
    }

    /**
     * Variant of {@link #flakyInWindow} excluding CI runs when {@code includeCi} is {@code false}. The newest runs of the milestone
     * answer the cases that take part in most of them. A case that had fewer than {@code window} results there is read again: from
     * its own results when at most {@link #RECENT_RUNS} of them count, else from the runs backwards until its window is full. So
     * neither a case with few results in the milestone walks all its runs, nor one with a long history there reads all of it. A
     * milestone that never published more than the newest runs has no more to read, however long the history of a case elsewhere is.
     * The results that a renumbered case had under its earlier numbers go on behind its own.
     */
    public Map<String, Integer> flakyInWindow(String project, String milestone, Collection<String> caseIds, int window,
            boolean includeCi) {
        if (window <= 0) {
            return Map.of();
        }
        String counted = includeCi ? COUNTED_RUN : COUNTED_NON_CI_RUN;
        String fromRuns = flagsFromRunsSql(counted);
        String own = sqlBuilder.wrapLateralLimit(FLAKY_OWN_PREFIX,
                FLAKY_OWN_RESULTS.formatted(sqlBuilder.applyLimit(FLAKY_OWN_RUN, "1"), counted), ":own_results", FLAKY_OWN_SUFFIX);
        boolean olderRuns = summary(project, milestone).map(Summary::publishSeq).orElse(0L) > RECENT_RUNS;
        Map<String, Integer> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            Map<String, List<Integer>> flags = flagsFromRuns(fromRuns, RECENT_RUNS, project, milestone, chunk, window);
            List<String> unfilled = chunk.stream()
                    .filter(id -> flags.getOrDefault(id, List.of()).size() < window).toList();
            if (olderRuns && !unfilled.isEmpty()) {
                List<String> longHistory = new ArrayList<>();
                ownResults(own, project, milestone, unfilled).forEach((id, results) -> {
                    if (results.size() > RECENT_RUNS) {
                        longHistory.add(id);
                    } else {
                        flags.put(id, newest(results, window));
                    }
                });
                if (!longHistory.isEmpty()) {
                    flags.putAll(flagsFromRuns(fromRuns, Integer.MAX_VALUE, project, milestone, longHistory, window));
                }
            }
            addEarlierNumbers(flags, project, milestone, chunk, window, includeCi);
            flags.forEach((id, found) -> {
                if (!found.isEmpty()) {
                    out.put(id, found.stream().mapToInt(Integer::intValue).sum());
                }
            });
        }
        return out;
    }

    private String flagsFromRunsSql(String counted) {
        String results = sqlBuilder.wrapLateralLimit("SELECT p.flaky_flag FROM (", FLAKY_RUNS.formatted(counted), ":runs",
                ") n CROSS JOIN LATERAL (" + sqlBuilder.applyLimit(FLAKY_RUN_RESULT, "1") + ") p ORDER BY n.publish_seq DESC");
        return sqlBuilder.wrapLateralLimit(FLAKY_LINKED_PREFIX, results, ":window", FLAKY_LINKED_SUFFIX);
    }

    /** The flaky flags of the newest results of each case in the {@code runs} newest runs; a case without a result has no entry. */
    private Map<String, List<Integer>> flagsFromRuns(String sql, int runs, String project, String milestone,
            List<String> caseIds, int window) {
        return jdbc.sql(sql).param("runs", runs).param("project", project).param("milestone", milestone)
                .param("ids", caseIds).param("window", window)
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getInt(2))).list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, HashMap::new,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
    }

    /** A counted result of a case with the publication of its run. */
    private record OwnResult(String caseId, int flaky, long publishSeq) {
    }

    /** The counted results of each case itself, one more than {@link #RECENT_RUNS} at most: so many tell that there may be others. */
    private Map<String, List<OwnResult>> ownResults(String sql, String project, String milestone, List<String> caseIds) {
        return jdbc.sql(sql).param("own_results", RECENT_RUNS + 1).param("project", project).param("milestone", milestone)
                .param("ids", caseIds)
                .query((rs, _) -> new OwnResult(rs.getString(1), rs.getInt(2), rs.getLong(3))).list().stream()
                .collect(Collectors.groupingBy(OwnResult::caseId));
    }

    /** Fills the windows of the renumbered cases with the counted results of their earlier numbers, which are all older. */
    private void addEarlierNumbers(Map<String, List<Integer>> flags, String project, String milestone, List<String> caseIds,
            int window, boolean includeCi) {
        Map<String, String> earlier = earlierNumbers(project, caseIds.stream()
                .filter(id -> flags.getOrDefault(id, List.of()).size() < window).toList());
        if (earlier.isEmpty()) {
            return;
        }
        Map<String, Long> linkedSeqs = jdbc.sql("SELECT case_id, linked_seq FROM test_case_milestone WHERE project_id = :project "
                + "AND milestone_id = :milestone AND case_id IN (:ids)")
                .param("project", project).param("milestone", milestone).param("ids", Set.copyOf(earlier.values()))
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getLong(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        Map<String, List<OwnResult>> results = new HashMap<>();
        String sql = sqlBuilder.wrapLateralLimit(EARLIER_PREFIX,
                EARLIER_RESULTS.formatted(includeCi ? PUBLISHED_RUN : PUBLISHED_NON_CI_RUN), ":window", EARLIER_SUFFIX);
        for (List<String> chunk : InLists.chunks(earlier.keySet())) {
            jdbc.sql(sql).param("project", project).param("milestone", milestone).param("window", window).param("ids", chunk)
                    .query((rs, _) -> new OwnResult(Objects.requireNonNull(earlier.get(rs.getString(1))), rs.getInt(2), rs.getLong(3)))
                    .list().stream().filter(r -> r.publishSeq() > linkedSeqs.getOrDefault(r.caseId(), Long.MAX_VALUE))
                    .forEach(r -> results.computeIfAbsent(r.caseId(), _ -> new ArrayList<>()).add(r));
        }
        results.forEach((id, found) -> {
            List<Integer> all = new ArrayList<>(flags.getOrDefault(id, List.of()));
            all.addAll(newest(found, window - all.size()));
            flags.put(id, all);
        });
    }

    /** The earlier numbers of the cases, also of those that were renumbered more than once, each with the case it is of now. */
    private Map<String, String> earlierNumbers(String project, List<String> caseIds) {
        Map<String, String> out = new HashMap<>();
        Map<String, String> last = caseIds.stream().collect(Collectors.toMap(id -> id, id -> id));
        while (!last.isEmpty()) {
            Map<String, String> before = new HashMap<>();
            for (List<String> chunk : InLists.chunks(last.keySet())) {
                Map<String, String> of = last;
                jdbc.sql("SELECT old_case_id, new_case_id FROM test_case_alias WHERE project_id = :project "
                        + "AND new_case_id IN (:ids)").param("project", project).param("ids", chunk)
                        .query((rs, _) -> Map.entry(rs.getString(1), Objects.requireNonNull(of.get(rs.getString(2))))).list()
                        .forEach(alias -> before.put(alias.getKey(), alias.getValue()));
            }
            // a name that was given back in version 16 leads to itself
            before.keySet().removeAll(out.keySet());
            caseIds.forEach(before.keySet()::remove);
            out.putAll(before);
            last = before;
        }
        return out;
    }

    private static List<Integer> newest(List<OwnResult> results, int window) {
        return results.stream()
                .sorted(Comparator.comparingLong(OwnResult::publishSeq).reversed()).limit(window).map(OwnResult::flaky).toList();
    }

    // ---- eager milestone summary & sequence

    public Optional<Summary> summary(String project, String milestone) {
        return jdbc.sql("SELECT project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version FROM test_ms_summary "
                + "WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).query((rs, _) -> summaryRow(rs)).optional();
    }

    /**
     * Ensures the eager 1:1 {@code test_ms_summary} row exists for a milestone and returns it. When there is none, the empty row
     * is inserted unless a transaction in flight inserts it first (that one is waited for), and the row is read again: it is
     * this transaction's or, committed, the other one's (READ COMMITTED).
     */
    public Summary ensureSummary(String project, String milestone) {
        return summary(project, milestone).orElseGet(() -> {
            insertEmptySummary(sqlBuilder, jdbc, project, milestone);
            return summary(project, milestone).orElseThrow();
        });
    }

    /**
     * Inserts the empty summary row of a milestone unless it exists (both callers then read the row again). The one
     * statement for it, shared with {@link TestMilestonePin}.
     */
    static void insertEmptySummary(SqlBuilder sqlBuilder, JdbcClient jdbc, String project, String milestone) {
        sqlBuilder.generateInsertUnlessKey("test_ms_summary", SUMMARY_COLUMNS, SUMMARY_KEY).insert(jdbc, statement -> statement
                .param("project_id", project).param("milestone_id", milestone).param("member_count", 0)
                .param("pass_count", 0).param("fail_count", 0).param("not_run_count", 0)
                .param("publish_seq", 0L).param("version", 0L));
    }

    /** Advances {@code publish_seq} on a milestone summary under project lock; returns the newly allocated sequence. */
    public long nextPublishSeq(@Valid Summary read) {
        long seq = read.publishSeq() + 1;
        int updated = jdbc.sql("UPDATE test_ms_summary SET publish_seq = :seq, version = version + 1 "
                + "WHERE project_id = :project AND milestone_id = :milestone AND version = :version")
                .param("seq", seq).param("project", read.projectId()).param("milestone", read.milestoneId())
                .param("version", read.version()).update();
        if (updated != 1) {
            throw new IllegalStateException("the milestone summary changed under its project lock: " + read.milestoneId());
        }
        return seq;
    }

    /** Summaries of all milestones of a project, keyed by {@code milestone_id}. */
    public Map<String, Summary> summaries(String project) {
        Map<String, Summary> out = new HashMap<>();
        jdbc.sql("SELECT project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version FROM test_ms_summary WHERE project_id = :project ORDER BY milestone_id")
                .param("project", project).query((rs, _) -> summaryRow(rs)).list()
                .forEach(s -> out.put(s.milestoneId(), s));
        return out;
    }

    /** Writes the recomputed counts of a milestone summary, bumping its lock version. */
    public void putSummary(@Valid Summary s) {
        jdbc.sql(sqlBuilder.generateUpsert("test_ms_summary", SUMMARY_COLUMNS, SUMMARY_KEY, SUMMARY_UPDATED, "version"))
                .param("project_id", s.projectId()).param("milestone_id", s.milestoneId())
                .param("member_count", s.members()).param("pass_count", s.pass())
                .param("fail_count", s.fail()).param("not_run_count", s.notRun())
                .param("publish_seq", s.publishSeq())
                .param("version", 0L).update();
    }

    /** The latest published results of one case in a milestone, newest first. */
    public List<Map.Entry<Run, Result>> caseResults(String project, String milestone, String caseId, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS_OF_U + ", r.case_id, r.shard_no, r.outcome, r.flaky_flag, "
                + "r.attempts, r.duration_ms, r.message FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = :project AND u.milestone_id = :milestone AND u.state = :published "
                + "AND r.case_id = :case ORDER BY u.publish_seq DESC", ":row_count"))
                .param("published", TestRunState.PUBLISHED.name())
                .param("project", project).param("milestone", milestone).param("case", caseId).param("row_count", limit)
                .query((rs, _) -> Map.entry(runRow(rs), resultRow(rs))).list();
    }

    /** Published results of one case across all milestones of a project, newest run first, before {@code beforeRunNo}. */
    public List<Map.Entry<Run, Result>> caseResultsPage(String project, String caseId, long beforeRunNo, int limit) {
        return caseResultsPage(project, caseId, List.of(), beforeRunNo, limit);
    }

    /** The same, only the results with any of {@code outcomes} when some are given. */
    public List<Map.Entry<Run, Result>> caseResultsPage(String project, String caseId, List<TestOutcome> outcomes,
            long beforeRunNo, int limit) {
        var spec = jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS_OF_U + ", r.case_id, r.shard_no, r.outcome, "
                + "r.flaky_flag, r.attempts, r.duration_ms, r.message " + resultsOfCase(outcomes)
                + " AND u.run_no < :before ORDER BY u.run_no DESC", ":row_count"))
                .param("published", TestRunState.PUBLISHED.name())
                .param("project", project).param("case", caseId).param("before", beforeRunNo).param("row_count", limit);
        if (!outcomes.isEmpty()) {
            spec = spec.param("outcomes", outcomes.stream().map(TestOutcome::name).toList());
        }
        return spec.query((rs, _) -> Map.entry(runRow(rs), resultRow(rs))).list();
    }

    /** How many results {@link #caseResultsPage} has for a case in all, with the same choice. */
    public long caseResultCount(String project, String caseId, List<TestOutcome> outcomes) {
        var spec = jdbc.sql("SELECT COUNT(*) " + resultsOfCase(outcomes))
                .param("published", TestRunState.PUBLISHED.name()).param("project", project).param("case", caseId);
        if (!outcomes.isEmpty()) {
            spec = spec.param("outcomes", outcomes.stream().map(TestOutcome::name).toList());
        }
        return spec.query(Long.class).single();
    }

    private static String resultsOfCase(List<TestOutcome> outcomes) {
        return "FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = :project AND u.state = :published AND r.case_id = :case"
                + (outcomes.isEmpty() ? "" : " AND r.outcome IN (:outcomes)");
    }

    /**
     * The published runs of a project made on a commit, newest first, at most {@code limit}: {@code commitPrefix} is at least the
     * first seven hexadecimal digits of the commit, as a deliverable names it.
     */
    public List<Run> publishedRunsOfCommit(String project, String commitPrefix, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + RUN_COLUMNS + " FROM test_run WHERE project_id = :project "
                + "AND state = :published AND ci_commit LIKE :commit ESCAPE '\\' ORDER BY run_no DESC", ":row_count"))
                .param("project", project).param("published", TestRunState.PUBLISHED.name())
                .param("commit", LikePattern.startsWith(commitPrefix)).param("row_count", limit).query((rs, _) -> runRow(rs)).list();
    }

    /**
     * The latest published result of each case of the project up to {@code at}, with its run; a case without one is left out. A
     * skipped result says nothing about its case and does not take the place of the result before it.
     */
    public Map<String, Map.Entry<Run, Result>> lastResultsUpTo(String project, Collection<String> caseIds, Instant at) {
        if (caseIds.isEmpty()) {
            return Map.of();
        }
        List<String> newest = jdbc.sql(sqlBuilder.applyLimit("SELECT id FROM test_run WHERE project_id = :project "
                + "AND state = :published AND published_at <= :at ORDER BY published_at DESC, run_no DESC", ":row_count"))
                .param("project", project).param("published", TestRunState.PUBLISHED.name()).param("at", UtcTime.toDb(at))
                .param("row_count", NEWEST_RUNS).query((rs, _) -> rs.getString(1)).list();
        if (newest.isEmpty()) {
            return Map.of();
        }
        Map<String, Map.Entry<Run, Result>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            lastResults(LAST_RESULTS.formatted(" AND r.run_id IN (:runs)"), project, chunk, at).param("runs", newest)
                    .query((rs, _) -> Map.entry(runRow(rs), resultRow(rs))).list()
                    .forEach(e -> out.put(e.getValue().caseId(), e));
        }
        // fewer runs than asked for are all there are, so a case without a result in them has none
        List<String> open = newest.size() < NEWEST_RUNS ? List.of()
                : caseIds.stream().filter(id -> !out.containsKey(id)).toList();
        for (List<String> chunk : InLists.chunks(open)) {
            lastResults(LAST_RESULTS.formatted(""), project, chunk, at)
                    .query((rs, _) -> Map.entry(runRow(rs), resultRow(rs))).list()
                    .forEach(e -> out.put(e.getValue().caseId(), e));
        }
        return out;
    }

    private JdbcClient.StatementSpec lastResults(String sql, String project, List<String> caseIds, Instant at) {
        return jdbc.sql(sql).param("project", project).param("published", TestRunState.PUBLISHED.name())
                .param("at", UtcTime.toDb(at)).param("ids", caseIds).param("skipped", TestOutcome.SKIP.name());
    }

    private static Run runRow(ResultSet rs) throws SQLException {
        long seq = rs.getLong("publish_seq");
        Long publishSeq = rs.wasNull() ? null : seq;
        return new Run(rs.getString("id"), rs.getString("project_id"), rs.getString("milestone_id"), rs.getLong("run_no"),
                rs.getString("run_key"), rs.getString("params_sha256"),
                rs.getString("environment"), TestRunSource.valueOf(rs.getString("source")), rs.getString("ci_subject"),
                rs.getString("ci_ref"), rs.getString("ci_commit"), rs.getInt("expected_shards"),
                TestRunState.valueOf(rs.getString("state")), publishSeq, rs.getInt("pass_count"), rs.getInt("fail_count"),
                rs.getInt("error_count"), rs.getInt("skip_count"), rs.getInt("flaky_count"), rs.getString("created_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")), UtcTime.read(rs, "published_at"),
                rs.getLong("version"));
    }

    private static Result resultRow(ResultSet rs) throws SQLException {
        long duration = rs.getLong("duration_ms");
        Long durationMs = rs.wasNull() ? null : duration;
        return new Result(rs.getString("case_id"), rs.getInt("shard_no"), TestOutcome.valueOf(rs.getString("outcome")),
                rs.getInt("flaky_flag") == 1, rs.getInt("attempts"), durationMs, rs.getString("message"));
    }

    private static CaseState stateRow(ResultSet rs) throws SQLException {
        return new CaseState(rs.getString("case_id"),
                TestOutcome.valueOf(rs.getString("outcome")), rs.getInt("flaky_flag") == 1, rs.getString("last_run_id"),
                rs.getLong("publish_seq"), Objects.requireNonNull(UtcTime.read(rs, "result_at")));
    }

    private static Summary summaryRow(ResultSet rs) throws SQLException {
        return new Summary(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                rs.getInt(6), rs.getLong(7), rs.getLong(8));
    }
}
