// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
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

/** The upgrade after which a skip moves no state ({@code V81__skips_move_no_state.sql}). */
@VeridgerKind("INT")
class SkipStatesMigrationTest {

    private static final Instant NOW = Instant.parse("2026-12-28T09:00:00Z");

    @TempDir
    Path temp;

    /** A project whose milestone has three runs, the second of them of the CI. */
    private static void addProject(JdbcClient jdbc, String project, boolean ciCounts) {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :id, 'Title', 1, 'user:owner')")
                .param("id", project).update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name) VALUES (:id, :project, 'Spring')")
                .param("id", project + "-M").param("project", project).update();
        for (String attribute : List.of("test_cases", "test_ci_gate")) {
            jdbc.sql("INSERT INTO project_attr (project_id, attr_name, val_key, val_text, main_flag, created_by, created_at) "
                    + "VALUES (:project, :attr, '-', :value, 0, 'user:owner', :at)").param("project", project)
                    .param("attr", attribute).param("value", ciCounts || "test_cases".equals(attribute) ? "Y" : "N")
                    .param("at", UtcTime.toDb(NOW)).update();
        }
        // as counted before: the skipped cases did not count as passed
        jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version) VALUES (:project, :milestone, 5, 1, 0, 4, 3, 7)")
                .param("project", project).param("milestone", project + "-M").update();
        for (int run = 1; run <= 3; run++) {
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                    + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                    + "created_by, created_at, published_at, version) VALUES (:id, :project, :milestone, :no, :id, :sha, :source, 1, "
                    + "'PUBLISHED', :no, 1, 0, 0, 0, 0, 'ci:runner', :at, :at, 0)")
                    .param("id", run(project, run)).param("project", project).param("milestone", project + "-M")
                    .param("no", run).param("sha", "a".repeat(64)).param("source", run == 2 ? "CI" : "LOCAL")
                    .param("at", UtcTime.toDb(NOW.plusSeconds(run))).update();
        }
    }

    private static String run(String project, int no) {
        return project + "-R" + no;
    }

    private static String caseId(String project, int no) {
        return project + "-TC-CLI-000" + no;
    }

    private static void addCase(JdbcClient jdbc, String project, int no) {
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, :project, 'CLI', :no, :no, 'Case', "
                + "'Purpose', :id, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", caseId(project, no)).param("project", project).param("no", no).param("at", UtcTime.toDb(NOW))
                .update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES (:project, :id, :milestone, 0, 0, 'claude:a', :at)").param("project", project)
                .param("id", caseId(project, no)).param("milestone", project + "-M").param("at", UtcTime.toDb(NOW)).update();
    }

    private static void addResult(JdbcClient jdbc, String project, int no, int run, String outcome) {
        jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "VALUES (:run, :id, 1, :outcome, 0, 1)").param("run", run(project, run)).param("id", caseId(project, no))
                .param("outcome", outcome).update();
    }

    /** The state as the earlier release wrote it: the result of the latest run, and the latest one outside the CI. */
    private static void addState(JdbcClient jdbc, String project, int no, String outcome, int run, String nonCiOutcome,
            int nonCiRun) {
        jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, "
                + "result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at) VALUES "
                + "(:project, :milestone, :id, :outcome, 0, :run, :seq, :at, :nonCiOutcome, 0, :nonCiRun, :nonCiSeq, :nonCiAt)")
                .param("project", project).param("milestone", project + "-M").param("id", caseId(project, no))
                .param("outcome", outcome).param("run", run(project, run)).param("seq", run)
                .param("at", UtcTime.toDb(NOW.plusSeconds(run))).param("nonCiOutcome", nonCiOutcome)
                .param("nonCiRun", run(project, nonCiRun)).param("nonCiSeq", nonCiRun)
                .param("nonCiAt", UtcTime.toDb(NOW.plusSeconds(nonCiRun))).update();
    }

    private static void fill(JdbcClient jdbc, String project, boolean ciCounts) {
        addProject(jdbc, project, ciCounts);
        // passed on Linux, then skipped on Windows
        addCase(jdbc, project, 1);
        addResult(jdbc, project, 1, 1, "PASS");
        addResult(jdbc, project, 1, 3, "SKIP");
        addState(jdbc, project, 1, "SKIP", 3, "SKIP", 3);
        // failed outside the CI, passed in the CI, then skipped
        addCase(jdbc, project, 2);
        addResult(jdbc, project, 2, 1, "FAIL");
        addResult(jdbc, project, 2, 2, "PASS");
        addResult(jdbc, project, 2, 3, "SKIP");
        addState(jdbc, project, 2, "SKIP", 3, "SKIP", 3);
        // never run but skipped
        addCase(jdbc, project, 3);
        addResult(jdbc, project, 3, 1, "SKIP");
        addResult(jdbc, project, 3, 3, "SKIP");
        addState(jdbc, project, 3, "SKIP", 3, "SKIP", 3);
        // skipped in the CI only: the state outside the CI was not a skip
        addCase(jdbc, project, 4);
        addResult(jdbc, project, 4, 1, "PASS");
        addResult(jdbc, project, 4, 2, "SKIP");
        addState(jdbc, project, 4, "SKIP", 2, "PASS", 1);
        // passed last: stays as it is
        addCase(jdbc, project, 5);
        addResult(jdbc, project, 5, 3, "PASS");
        addState(jdbc, project, 5, "PASS", 3, "PASS", 3);
    }

    /** Another run of the CI of the project, after the three of {@link #addProject}. */
    private static void addRun(JdbcClient jdbc, String project, int run) {
        jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                + "created_by, created_at, published_at, version) VALUES (:id, :project, :milestone, :no, :id, :sha, 'CI', 1, "
                + "'PUBLISHED', :no, 1, 0, 0, 0, 0, 'ci:runner', :at, :at, 0)")
                .param("id", run(project, run)).param("project", project).param("milestone", project + "-M")
                .param("no", run).param("sha", "a".repeat(64)).param("at", UtcTime.toDb(NOW.plusSeconds(run))).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10501")
    @Test
    @DisplayName("a milestone without a state that a skip set counts again when a skip was among the latest "
            + "results of a case that "
            + "passed on a retry, which without the skip is unstable")
    void aSkipInTheWindowOfAFlakyCaseCountsAgain() {
        try (SchemaCopy schema = SchemaCopy.at(80)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            addProject(jdbc, "WIN", true);
            for (int run = 4; run <= 6; run++) {
                addRun(jdbc, "WIN", run);
            }
            addCase(jdbc, "WIN", 1);
            // newest first: passed on a retry, skipped, two clean passes, passed on a retry twice
            for (int run = 1; run <= 6; run++) {
                addResult(jdbc, "WIN", 1, run, run == 5 ? "SKIP" : "PASS");
            }
            jdbc.sql("UPDATE test_result SET flaky_flag = 1 WHERE run_id IN ('WIN-R1', 'WIN-R2', 'WIN-R6')").update();
            addState(jdbc, "WIN", 1, "PASS", 6, "PASS", 6);
            jdbc.sql("UPDATE test_case_state SET flaky_flag = 1, non_ci_flaky_flag = 1").update();
            jdbc.sql("UPDATE test_ms_summary SET member_count = 1, pass_count = 1, not_run_count = 0 "
                    + "WHERE project_id = 'WIN'").update();

            SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v81"), 81).toUri().toString(), NOW).migrate();

            assertThat(counts(jdbc, "WIN")).containsExactly(1, 0, 1, 0, 3, 8);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10502")
    @Test
    @DisplayName("a case that got another number and was skipped since goes back to the result it had under its earlier number")
    void aRenumberedCaseKeepsItsEarlierResult() {
        try (SchemaCopy schema = SchemaCopy.at(80)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            addProject(jdbc, "NEW", false);
            addCase(jdbc, "NEW", 1);
            addCase(jdbc, "NEW", 2);
            jdbc.sql("UPDATE test_case SET state = 'RETIRED' WHERE id = :id").param("id", caseId("NEW", 1)).update();
            jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                    + "VALUES ('NEW', :old, :new, 'user:owner', :at)").param("old", caseId("NEW", 1))
                    .param("new", caseId("NEW", 2)).param("at", UtcTime.toDb(NOW)).update();
            addResult(jdbc, "NEW", 1, 1, "PASS");
            addResult(jdbc, "NEW", 2, 3, "SKIP");
            addState(jdbc, "NEW", 2, "SKIP", 3, "SKIP", 3);

            SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v81"), 81).toUri().toString(), NOW).migrate();

            assertThat(states(jdbc, "NEW")).containsExactly("%1$s-TC-CLI-0002 PASS %1$s-R1 PASS %1$s-R1".formatted("NEW"));
            assertThat(counts(jdbc, "NEW")).containsExactly(1, 1, 0, 0, 3, 8);
        }
    }

    private static List<String> states(JdbcClient jdbc, String project) {
        return jdbc.sql("SELECT case_id, outcome, last_run_id, non_ci_outcome, non_ci_run_id FROM test_case_state "
                + "WHERE project_id = :project ORDER BY case_id").param("project", project)
                .query((rs, _) -> String.join(" ", rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                .list();
    }

    private static List<Integer> counts(JdbcClient jdbc, String project) {
        return jdbc.sql("SELECT member_count, pass_count, fail_count, not_run_count, publish_seq, version FROM test_ms_summary "
                + "WHERE project_id = :project").param("project", project)
                .query((rs, _) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)))
                .single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10465")
    @Test
    @DisplayName("a state that a skip set goes back to the latest result of the case that was not a skip, a case with skips only "
            + "loses its state, and the milestone counts its cases again, with or without the results of the CI")
    void skipsLeaveNoState() {
        try (SchemaCopy schema = SchemaCopy.at(80)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            fill(jdbc, "OWN", false);
            fill(jdbc, "GATE", true);

            assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v81"), 81).toUri().toString(), NOW).migrate()).containsExactly(81);

            for (String project : List.of("OWN", "GATE")) {
                assertThat(states(jdbc, project)).containsExactly(
                        "%1$s-TC-CLI-0001 PASS %1$s-R1 PASS %1$s-R1".formatted(project),
                        "%1$s-TC-CLI-0002 PASS %1$s-R2 FAIL %1$s-R1".formatted(project),
                        "%1$s-TC-CLI-0004 PASS %1$s-R1 PASS %1$s-R1".formatted(project),
                        "%1$s-TC-CLI-0005 PASS %1$s-R3 PASS %1$s-R3".formatted(project));
            }
            assertThat(counts(jdbc, "OWN")).as("without the results of the CI").isEqualTo(List.of(5, 3, 1, 1, 3, 8));
            assertThat(counts(jdbc, "GATE")).as("with the results of the CI").isEqualTo(List.of(5, 4, 0, 1, 3, 8));
        }
    }
}
