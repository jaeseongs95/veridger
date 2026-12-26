// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.SchemaCopy;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.testplatform.database.TestSql;

/** The upgrade that counts the milestones by the changed defaults of the test attributes ({@code V70__default_test_counts.sql}). */
@VeridgerKind("INT")
class DefaultTestCountsMigrationTest {

    private static final Instant NOW = Instant.parse("2026-12-26T09:00:00Z");
    private static final int RUNS = 6;

    @TempDir
    Path temp;

    /** A project with test cases, one milestone and the stored counts that an earlier release left there. */
    private static void addProject(JdbcClient jdbc, String project, String milestone) {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :id, 'Title', 1, 'user:owner')")
                .param("id", project).update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name) VALUES (:id, :project, 'Spring')")
                .param("id", milestone).param("project", project).update();
        setAttribute(jdbc, project, "test_cases", "Y");
        jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version) VALUES (:project, :milestone, 5, 1, 0, 4, :seq, 3)")
                .param("project", project).param("milestone", milestone).param("seq", RUNS).update();
    }

    private static void setAttribute(JdbcClient jdbc, String project, String attribute, String value) {
        jdbc.sql("INSERT INTO project_attr (project_id, attr_name, val_key, val_text, main_flag, created_by, created_at) "
                + "VALUES (:project, :attr, '-', :value, 0, 'user:owner', :at)").param("project", project)
                .param("attr", attribute).param("value", value).param("at", UtcTime.toDb(NOW)).update();
    }

    /**
     * An enabled case of the milestone with its latest result in the newest run of the pipeline (null: none), its latest result
     * outside the pipeline (null: none), and the numbers of the runs in which it passed only on a retry.
     */
    private static void addCase(JdbcClient jdbc, int no, @Nullable String ciOutcome, @Nullable String ownOutcome,
            Set<Integer> retried) {
        String id = "P1-TC-UNIT-000" + no;
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, 'P1', 'UNIT', :no, :no, 'Case', "
                + "'Purpose', :id, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", id).param("no", no).param("at", UtcTime.toDb(NOW)).update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES ('P1', :id, 'M1', 0, 0, 'claude:a', :at)")
                .param("id", id).param("at", UtcTime.toDb(NOW)).update();
        if (ciOutcome == null) {
            return;
        }
        for (int run = 1; run <= RUNS; run++) {
            jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                    + "VALUES (:run, :id, 1, :outcome, :flaky, 1)").param("run", "R" + run).param("id", id)
                    .param("outcome", ciOutcome).param("flaky", retried.contains(run) ? 1 : 0).update();
        }
        Integer ownFlaky = ownOutcome == null ? null : 0;
        jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, "
                + "result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at) VALUES "
                + "('P1', 'M1', :id, :outcome, :flaky, 'R6', 6, :at, :own, :ownFlaky, :ownRun, :ownSeq, :ownAt)")
                .param("id", id).param("outcome", ciOutcome).param("flaky", retried.contains(RUNS) ? 1 : 0)
                .param("at", UtcTime.toDb(NOW)).param("own", ownOutcome).param("ownFlaky", ownFlaky)
                .param("ownRun", ownOutcome == null ? null : "R1").param("ownSeq", ownFlaky == null ? null : 1L)
                .param("ownAt", ownOutcome == null ? null : UtcTime.toDb(NOW)).update();
    }

    private static List<Integer> counts(JdbcClient jdbc, String project) {
        return jdbc.sql("SELECT member_count, pass_count, fail_count, not_run_count, publish_seq, version FROM test_ms_summary "
                + "WHERE project_id = :project").param("project", project)
                .query((rs, _) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)))
                .single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10262")
    @Test
    @DisplayName("the milestones of a project that follows a changed default of test_ci_gate are counted by it, a case that passes only "
            + "on retries as failed, and those of a project with a value of its own stay as they are")
    void theCountsFollowTheChangedDefault() {
        try (SchemaCopy schema = SchemaCopy.at(69)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            addProject(jdbc, "P1", "M1");
            addProject(jdbc, "P2", "M2");
            setAttribute(jdbc, "P2", "test_ci_gate", "N");
            jdbc.sql("UPDATE project_attr_def SET default_val = 'Y', version = version + 1 WHERE attr_name = 'test_ci_gate'")
                    .update();
            for (int run = 1; run <= RUNS; run++) {
                jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                        + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                        + "created_by, created_at, published_at, version) VALUES (:id, 'P1', 'M1', :no, :id, :sha, 'CI', 1, "
                        + "'PUBLISHED', :no, 1, 0, 0, 0, 0, 'ci:runner', :at, :at, 0)").param("id", "R" + run).param("no", run)
                        .param("sha", "a".repeat(64)).param("at", UtcTime.toDb(NOW)).update();
            }
            addCase(jdbc, 1, "PASS", null, Set.of());
            addCase(jdbc, 2, "FAIL", "PASS", Set.of());
            addCase(jdbc, 3, null, null, Set.of());
            // the latest five results are those of the runs 2 to 6
            addCase(jdbc, 4, "PASS", null, Set.of(2, 4, 6));
            addCase(jdbc, 5, "PASS", null, Set.of(1, 4, 6));

            assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v70"), 70).toUri().toString(), NOW).migrate()).containsExactly(70);

            assertThat(counts(jdbc, "P1")).as("members, passed, failed, not run, sequence, version")
                    .containsExactly(5, 2, 2, 1, RUNS, 4);
            assertThat(counts(jdbc, "P2")).as("a project with its own value").containsExactly(5, 1, 0, 4, RUNS, 3);
        }
    }
}
