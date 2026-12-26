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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    /** The first run is of an author, the later ones are of the CI: the latest five results are those of the runs 3 to 7. */
    private static final int RUNS = 7;
    private static final String TEST_CASES = "test_cases";
    private static final String TEST_CI_GATE = "test_ci_gate";
    /** What an earlier release stored for a milestone, which no count of its cases gives. */
    private static final List<Integer> STORED = List.of(9, 0, 9, 0, RUNS, 3);

    @TempDir
    Path temp;

    /**
     * A project with a value of its own for the attributes that are given (null: it follows the default), and one milestone of five
     * cases: one passes, one fails in the CI and passed for its author, one has no result, one passed only on a retry in three of
     * its latest five results, and one in two of them.
     */
    private static void addProject(JdbcClient jdbc, String project, @Nullable String testCases, @Nullable String ciGate) {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :id, 'Title', 1, 'user:owner')")
                .param("id", project).update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name) VALUES (:id, :project, 'Spring')")
                .param("id", milestoneOf(project)).param("project", project).update();
        setAttribute(jdbc, project, TEST_CASES, testCases);
        setAttribute(jdbc, project, TEST_CI_GATE, ciGate);
        jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version) VALUES (:project, :milestone, 9, 0, 9, 0, :seq, 3)")
                .param("project", project).param("milestone", milestoneOf(project)).param("seq", RUNS).update();
        for (int run = 1; run <= RUNS; run++) {
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                    + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                    + "created_by, created_at, published_at, version) VALUES (:id, :project, :milestone, :no, :id, :sha, :source, 1, "
                    + "'PUBLISHED', :no, 1, 0, 0, 0, 0, 'ci:runner', :at, :at, 0)")
                    .param("id", runOf(project, run)).param("project", project).param("milestone", milestoneOf(project))
                    .param("no", run).param("sha", "a".repeat(64)).param("source", run == 1 ? "LOCAL" : "CI")
                    .param("at", UtcTime.toDb(NOW)).update();
        }
        addCase(jdbc, project, 1, "PASS", null, Set.of());
        addCase(jdbc, project, 2, "FAIL", "PASS", Set.of());
        addCase(jdbc, project, 3, null, null, Set.of());
        addCase(jdbc, project, 4, "PASS", null, Set.of(3, 5, 7));
        addCase(jdbc, project, 5, "PASS", null, Set.of(2, 5, 7));
    }

    private static String milestoneOf(String project) {
        return project + "-M";
    }

    private static String runOf(String project, int run) {
        return project + "-R" + run;
    }

    private static void setAttribute(JdbcClient jdbc, String project, String attribute, @Nullable String value) {
        if (value != null) {
            jdbc.sql("INSERT INTO project_attr (project_id, attr_name, val_key, val_text, main_flag, created_by, created_at) "
                    + "VALUES (:project, :attr, '-', :value, 0, 'user:owner', :at)").param("project", project)
                    .param("attr", attribute).param("value", value).param("at", UtcTime.toDb(NOW)).update();
        }
    }

    /** Turns the default of the attribute on, as the owner does it in the console. */
    private static void turnOnByDefault(JdbcClient jdbc, String attribute) {
        assertThat(jdbc.sql("UPDATE project_attr_def SET default_val = 'Y', version = version + 1 WHERE attr_name = :attr")
                .param("attr", attribute).update()).isEqualTo(1);
    }

    /**
     * An enabled case of the milestone with its result in every run of the CI (null: none), its result in the run of its author
     * (null: none), and the numbers of the runs in which it passed only on a retry.
     */
    private static void addCase(JdbcClient jdbc, String project, int no, @Nullable String ciOutcome, @Nullable String ownOutcome,
            Set<Integer> retried) {
        String id = project + "-TC-UNIT-000" + no;
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, :project, 'UNIT', :no, :no, 'Case', "
                + "'Purpose', :id, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", id).param("project", project).param("no", no).param("at", UtcTime.toDb(NOW)).update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES (:project, :id, :milestone, 0, 0, 'claude:a', :at)").param("project", project)
                .param("id", id).param("milestone", milestoneOf(project)).param("at", UtcTime.toDb(NOW)).update();
        if (ciOutcome == null) {
            return;
        }
        for (int run = 1; run <= RUNS; run++) {
            String outcome = run == 1 ? ownOutcome : ciOutcome;
            if (outcome != null) {
                jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                        + "VALUES (:run, :id, 1, :outcome, :flaky, 1)").param("run", runOf(project, run)).param("id", id)
                        .param("outcome", outcome).param("flaky", retried.contains(run) ? 1 : 0).update();
            }
        }
        jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, "
                + "result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at) VALUES "
                + "(:project, :milestone, :id, :outcome, :flaky, :run, :seq, :at, :own, :ownFlaky, :ownRun, :ownSeq, :ownAt)")
                .param("project", project).param("milestone", milestoneOf(project)).param("id", id)
                .param("outcome", ciOutcome).param("flaky", retried.contains(RUNS) ? 1 : 0)
                .param("run", runOf(project, RUNS)).param("seq", RUNS).param("at", UtcTime.toDb(NOW))
                .param("own", ownOutcome).param("ownFlaky", ownOutcome == null ? null : 0)
                .param("ownRun", ownOutcome == null ? null : runOf(project, 1)).param("ownSeq", ownOutcome == null ? null : 1L)
                .param("ownAt", ownOutcome == null ? null : UtcTime.toDb(NOW)).update();
    }

    private void upgrade(SchemaCopy schema) {
        assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(),
                SchemaFiles.shippedUpTo(temp.resolve("v70"), 70).toUri().toString(), NOW).migrate()).containsExactly(70);
    }

    /** The stored counts of the milestone of a project: members, passed, failed, not run, sequence and version. */
    private static List<Integer> counts(JdbcClient jdbc, String project) {
        return jdbc.sql("SELECT member_count, pass_count, fail_count, not_run_count, publish_seq, version FROM test_ms_summary "
                + "WHERE project_id = :project").param("project", project)
                .query((rs, _) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)))
                .single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10262")
    @ParameterizedTest
    @CsvSource({TEST_CI_GATE, TEST_CASES})
    @DisplayName("the milestones of a project that follows a changed default of test_ci_gate or of test_cases are counted by it, a case "
            + "that passes only on retries as failed, and those of a project that does not follow it stay as they are")
    void theCountsFollowTheChangedDefault(String changed) {
        boolean ciGateChanged = TEST_CI_GATE.equals(changed);
        try (SchemaCopy schema = SchemaCopy.at(69)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            addProject(jdbc, "FOLLOWS", ciGateChanged ? "Y" : null, ciGateChanged ? null : "Y");
            addProject(jdbc, "OWN", ciGateChanged ? "Y" : "N", ciGateChanged ? "N" : "Y");
            addProject(jdbc, "OTHER", ciGateChanged ? null : "Y", ciGateChanged ? "Y" : null);
            turnOnByDefault(jdbc, changed);

            upgrade(schema);

            assertThat(counts(jdbc, "FOLLOWS")).isEqualTo(List.of(5, 2, 2, 1, RUNS, 4));
            assertThat(counts(jdbc, "OWN")).as("a project with values of its own").isEqualTo(STORED);
            assertThat(counts(jdbc, "OTHER")).as("a project that follows the other default alone").isEqualTo(STORED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10294")
    @Test
    @DisplayName("a changed default of test_ci_gate counts the results outside the CI alone while test cases are off by default")
    void theCiDoesNotCountWithoutTestCases() {
        try (SchemaCopy schema = SchemaCopy.at(69)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            addProject(jdbc, "FOLLOWS", null, null);
            turnOnByDefault(jdbc, TEST_CI_GATE);

            upgrade(schema);

            assertThat(counts(jdbc, "FOLLOWS")).isEqualTo(List.of(5, 1, 0, 4, RUNS, 4));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10295")
    @Test
    @DisplayName("with the definitions of the attributes as they were made the upgrade counts no milestone again")
    void unchangedDefaultsLeaveTheCounts() {
        try (SchemaCopy schema = SchemaCopy.at(69)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            addProject(jdbc, "FOLLOWS", null, null);
            addProject(jdbc, "OWN", "Y", "Y");

            upgrade(schema);

            assertThat(counts(jdbc, "FOLLOWS")).isEqualTo(STORED);
            assertThat(counts(jdbc, "OWN")).isEqualTo(STORED);
        }
    }
}
