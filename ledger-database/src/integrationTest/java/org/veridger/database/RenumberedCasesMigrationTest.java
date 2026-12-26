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

/** The upgrade that brings back how renumbered cases stand ({@code V71__renumbered_case_states.sql}). */
@VeridgerKind("INT")
class RenumberedCasesMigrationTest {

    private static final Instant NOW = Instant.parse("2026-12-27T09:00:00Z");

    private static final List<String> KINDS = List.of("INT", "UNIT", "CLI");

    @TempDir
    Path temp;

    /** A project whose milestone has four runs, the second of them of the CI, and counts six cases, of which one has passed. */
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
        jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version) VALUES (:project, :milestone, 6, 1, 0, 5, 4, 3)")
                .param("project", project).param("milestone", project + "-M").update();
        for (int run = 1; run <= 4; run++) {
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                    + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                    + "created_by, created_at, published_at, version) VALUES (:id, :project, :milestone, :no, :id, :sha, :source, 1, "
                    + "'PUBLISHED', :no, 1, 0, 0, 0, 0, 'ci:runner', :at, :at, 0)")
                    .param("id", project + "-R" + run).param("project", project).param("milestone", project + "-M")
                    .param("no", run).param("sha", "a".repeat(64)).param("source", run == 2 ? "CI" : "LOCAL")
                    .param("at", UtcTime.toDb(NOW)).update();
        }
    }

    private static void addCase(JdbcClient jdbc, String project, String kind, int no, String state) {
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, :project, :kind, :no, :caseNo, 'Case', "
                + "'Purpose', :id, :state, 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", caseId(project, kind, no)).param("project", project).param("kind", kind).param("no", no)
                .param("caseNo", 100 * KINDS.indexOf(kind) + no).param("state", state).param("at", UtcTime.toDb(NOW)).update();
    }

    private static String caseId(String project, String kind, int no) {
        return project + "-TC-" + kind + "-000" + no;
    }

    /** A case that was renumbered from INT to UNIT and is linked to the milestone after its run {@code linkedSeq}. */
    private static void addRenumbered(JdbcClient jdbc, String project, int no, int linkedSeq) {
        addCase(jdbc, project, "INT", no, "RETIRED");
        addCase(jdbc, project, "UNIT", no, "ACTIVE");
        addAlias(jdbc, caseId(project, "INT", no), caseId(project, "UNIT", no), project);
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES (:project, :id, :milestone, 0, :seq, 'claude:a', :at)").param("project", project)
                .param("id", caseId(project, "UNIT", no)).param("milestone", project + "-M").param("seq", linkedSeq)
                .param("at", UtcTime.toDb(NOW)).update();
    }

    private static void addAlias(JdbcClient jdbc, String old, String now, String project) {
        jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                + "VALUES (:project, :old, :new, 'user:owner', :at)").param("project", project)
                .param("old", old).param("new", now).param("at", UtcTime.toDb(NOW)).update();
    }

    /** A result of the earlier number of a case. */
    private static void addResult(JdbcClient jdbc, String project, int no, int run, String outcome, boolean retried) {
        addResult(jdbc, project, caseId(project, "INT", no), run, outcome, retried);
    }

    private static void addResult(JdbcClient jdbc, String project, String caseId, int run, String outcome, boolean retried) {
        jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "VALUES (:run, :id, 1, :outcome, :flaky, 1)").param("run", project + "-R" + run)
                .param("id", caseId).param("outcome", outcome).param("flaky", retried ? 1 : 0).update();
    }

    private static void fill(JdbcClient jdbc, String project, boolean ciCounts) {
        addProject(jdbc, project, ciCounts);
        addRenumbered(jdbc, project, 1, 0);
        addResult(jdbc, project, 1, 1, "PASS", false);
        addResult(jdbc, project, 1, 2, "FAIL", false);
        addRenumbered(jdbc, project, 2, 0);
        addResult(jdbc, project, 2, 1, "PASS", false);
        addRenumbered(jdbc, project, 3, 0);
        addResult(jdbc, project, 3, 1, "PASS", true);
        addRenumbered(jdbc, project, 4, 2);
        addResult(jdbc, project, 4, 1, "PASS", false);
        // this one was renumbered twice and passed on a retry three times
        addRenumbered(jdbc, project, 6, 0);
        addCase(jdbc, project, "CLI", 6, "RETIRED");
        addAlias(jdbc, caseId(project, "CLI", 6), caseId(project, "INT", 6), project);
        addResult(jdbc, project, caseId(project, "CLI", 6), 1, "PASS", true);
        addResult(jdbc, project, 6, 3, "PASS", true);
        addResult(jdbc, project, 6, 4, "PASS", true);
        // this one has run under its new number already
        addRenumbered(jdbc, project, 5, 0);
        addResult(jdbc, project, 5, 1, "FAIL", false);
        jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, "
                + "result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at) VALUES "
                + "(:project, :milestone, :id, 'PASS', 0, :run, 2, :at, 'PASS', 0, :run, 2, :at)").param("project", project)
                .param("milestone", project + "-M").param("id", caseId(project, "UNIT", 5)).param("run", project + "-R2")
                .param("at", UtcTime.toDb(NOW)).update();
    }

    /** The states of the cases of a project: the case, the latest result with its run, and the latest one outside the CI. */
    private static List<String> states(JdbcClient jdbc, String project) {
        return jdbc.sql("SELECT case_id, outcome, last_run_id, non_ci_outcome, non_ci_run_id FROM test_case_state "
                + "WHERE project_id = :project ORDER BY case_id").param("project", project)
                .query((rs, _) -> String.join(" ", rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                .list();
    }

    /** The stored counts of the milestone of a project: members, passed, failed, not run, sequence and version. */
    private static List<Integer> counts(JdbcClient jdbc, String project) {
        return jdbc.sql("SELECT member_count, pass_count, fail_count, not_run_count, publish_seq, version FROM test_ms_summary "
                + "WHERE project_id = :project").param("project", project)
                .query((rs, _) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)))
                .single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10319")
    @Test
    @DisplayName("a renumbered case stands in its milestone as the results of its earlier number say, and the milestone counts it so; "
            + "the results of every earlier number decide whether it is unstable; a result from before the link does not count, and a case that has run since stays as it is")
    void theStandingComesBack() {
        try (SchemaCopy schema = SchemaCopy.at(70)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            fill(jdbc, "OWN", false);
            fill(jdbc, "GATE", true);

            assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v71"), 71).toUri().toString(), NOW).migrate()).containsExactly(71);

            for (String project : List.of("OWN", "GATE")) {
                assertThat(states(jdbc, project)).containsExactly(
                        "%1$s-TC-UNIT-0001 FAIL %1$s-R2 PASS %1$s-R1".formatted(project),
                        "%1$s-TC-UNIT-0002 PASS %1$s-R1 PASS %1$s-R1".formatted(project),
                        "%1$s-TC-UNIT-0003 PASS %1$s-R1 PASS %1$s-R1".formatted(project),
                        "%1$s-TC-UNIT-0005 PASS %1$s-R2 PASS %1$s-R2".formatted(project),
                        "%1$s-TC-UNIT-0006 PASS %1$s-R4 PASS %1$s-R4".formatted(project));
            }
            assertThat(counts(jdbc, "OWN")).as("without the results of the CI").isEqualTo(List.of(6, 4, 1, 1, 4, 4));
            assertThat(counts(jdbc, "GATE")).as("with the results of the CI").isEqualTo(List.of(6, 3, 2, 1, 4, 4));
        }
    }
}
