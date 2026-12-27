// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.support.SchemaCopy;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.testplatform.database.TestSql;

/** The upgrade that ends the waivers of test cases ({@code V68__no_case_waivers.sql}). */
@VeridgerKind("INT")
class CaseWaiverRemovalMigrationTest {

    private static final Instant NOW = Instant.parse("2026-12-24T09:00:00Z");
    private static final Instant BEFORE = NOW.minus(Duration.ofDays(3));

    @TempDir
    Path temp;

    /** The migration of a release whose last file is V68. */
    private SchemaMigrator migrator(SchemaCopy schema) {
        return SchemaFiles.migrator(schema.dataSource(), schema.name(),
                SchemaFiles.shippedUpTo(temp.resolve("v68"), 68).toUri().toString(), NOW);
    }

    /** An enabled case of the milestone with its latest result, or none, and whether a waiver of it was approved. */
    private static void addCase(JdbcClient jdbc, int no, @Nullable String outcome, boolean waived) {
        String id = "P1-TC-UNIT-000" + no;
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, 'P1', 'UNIT', :no, :no, 'Case', "
                + "'Purpose', :id, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", id).param("no", no).param("at", UtcTime.toDb(BEFORE)).update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES ('P1', :id, 'M1', 0, 0, 'claude:a', :at)")
                .param("id", id).param("at", UtcTime.toDb(BEFORE)).update();
        if (outcome != null) {
            jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, "
                    + "publish_seq, result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, "
                    + "non_ci_result_at) VALUES ('P1', 'M1', :id, :outcome, 0, 'R1', 1, :at, :outcome, 0, 'R1', 1, :at)")
                    .param("id", id).param("outcome", outcome).param("at", UtcTime.toDb(BEFORE)).update();
        }
        if (waived) {
            jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, reason, state, "
                    + "requested_by, requested_at, decided_by, decided_at, decide_reason, version) VALUES (:id, 'P1', 'M1', :id, "
                    + "'FAIL', 'known', 'APPROVED', 'claude:a', :at, 'claude:r', :at, 'ok', 1)")
                    .param("id", id).param("at", UtcTime.toDb(BEFORE)).update();
        }
    }

    private static void grant(JdbcClient jdbc, long id, String scope) {
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, active_key, "
                + "session_no) VALUES (:id, 'claude:r', 'P1', :scope, 'user:owner', :at, :key, 1)")
                .param("id", id).param("scope", scope).param("at", UtcTime.toDb(BEFORE))
                .param("key", "claude:r|P1|" + scope.toLowerCase(java.util.Locale.ROOT)).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10060")
    @Test
    @DisplayName("cases that an approved waiver let pass count by their results again, the scope that decided waivers is closed and the history stays")
    void waivedCasesCountByTheirResults() {
        try (SchemaCopy schema = SchemaCopy.at(67)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'One', 1, 'user:owner')")
                    .update();
            jdbc.sql("INSERT INTO milestone (id, project_id, name) VALUES ('M1', 'P1', 'Spring')").update();
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, expected_shards, "
                    + "state, pass_count, fail_count, error_count, skip_count, flaky_count, created_by, created_at, version) VALUES "
                    + "('R1', 'P1', 'M1', 1, 'r1', :sha, 'LOCAL', 1, 'PUBLISHED', 2, 1, 0, 0, 0, 'claude:a', :at, 0)")
                    .param("sha", "a".repeat(64)).param("at", UtcTime.toDb(BEFORE)).update();
            addCase(jdbc, 1, "PASS", false);
            addCase(jdbc, 2, "PASS", true);
            addCase(jdbc, 3, "FAIL", true);
            addCase(jdbc, 4, null, true);
            jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                    + "waived_count, publish_seq, version) VALUES ('P1', 'M1', 4, 1, 0, 0, 3, 1, 7)").update();
            jdbc.sql("INSERT INTO history (id, entity, entity_id, op, changes, reason, author_id, login, actor_assurance, "
                    + "operation_key, occurred_at, owner_key, project_id) VALUES (900, 'TEST_CASE', 'P1-TC-UNIT-0003', 'EDIT', '{}', "
                    + "'waived for now', 'claude:r', 'reviewer', 'DECLARED', 'op', :at, 'P1-TC-UNIT-0003', 'P1')")
                    .param("at", UtcTime.toDb(BEFORE)).update();
            grant(jdbc, 1, "VERIFY");
            grant(jdbc, 2, "TEST_REVIEW");

            assertThat(migrator(schema).migrate()).containsExactly(68);

            assertThat(jdbc.sql("SELECT member_count, pass_count, fail_count, not_run_count, publish_seq, version FROM test_ms_summary")
                    .query((rs, _) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)))
                    .single()).as("members, passed, failed, not run, sequence, version").containsExactly(4, 2, 1, 1, 1, 0);
            assertThat(new GrantStateRepository(jdbc).findLive(AuthorId.of("claude:r"), NOW)).extracting(SessionGrant::scope)
                    .containsExactly(Scope.VERIFY);
            assertThat(jdbc.sql("SELECT active_key FROM session_grant WHERE id = 2").query(String.class).single())
                    .isEqualTo(SessionGrant.revokedKey(2));
            assertThat(jdbc.sql("SELECT reason FROM history WHERE id = 900").query(String.class).single())
                    .isEqualTo("waived for now");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10293")
    @Test
    @DisplayName("a waived case that passed only on retries in the CI is failed after the whole upgrade where the changed default lets the CI count")
    void aWaivedUnstableCaseIsFailedWhereTheCiCountsByDefault() {
        try (SchemaCopy schema = SchemaCopy.at(67)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'One', 1, 'user:owner')")
                    .update();
            jdbc.sql("INSERT INTO milestone (id, project_id, name) VALUES ('M1', 'P1', 'Spring')").update();
            jdbc.sql("INSERT INTO project_attr (project_id, attr_name, val_key, val_text, main_flag, created_by, created_at) "
                    + "VALUES ('P1', 'test_cases', '-', 'Y', 0, 'user:owner', :at)").param("at", UtcTime.toDb(BEFORE)).update();
            jdbc.sql("UPDATE project_attr_def SET default_val = 'Y', version = version + 1 WHERE attr_name = 'test_ci_gate'")
                    .update();
            addCase(jdbc, 1, null, true);
            for (int run = 1; run <= 3; run++) {
                jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                        + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                        + "created_by, created_at, published_at, version) VALUES (:id, 'P1', 'M1', :no, :id, :sha, 'CI', 1, "
                        + "'PUBLISHED', :no, 1, 0, 0, 0, 1, 'ci:runner', :at, :at, 0)").param("id", "R" + run).param("no", run)
                        .param("sha", "a".repeat(64)).param("at", UtcTime.toDb(BEFORE)).update();
                jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                        + "VALUES (:run, 'P1-TC-UNIT-0001', 1, 'PASS', 1, 2)").param("run", "R" + run).update();
            }
            jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, "
                    + "publish_seq, result_at) VALUES ('P1', 'M1', 'P1-TC-UNIT-0001', 'PASS', 1, 'R3', 3, :at)")
                    .param("at", UtcTime.toDb(BEFORE)).update();
            jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                    + "waived_count, publish_seq, version) VALUES ('P1', 'M1', 1, 0, 0, 0, 1, 3, 7)").update();

            assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v70"), 70).toUri().toString(), NOW).migrate()).containsExactly(68, 69, 70);

            assertThat(jdbc.sql("SELECT member_count, pass_count, fail_count, not_run_count FROM test_ms_summary")
                    .query((rs, _) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4))).single())
                    .as("members, passed, failed, not run").containsExactly(1, 0, 1, 0);
        }
    }
}
