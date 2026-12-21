// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseV17BackfillRepository;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.QueryRows;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.support.UpgradeSchema;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseText;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchemaServices;

/**
 * TCM-UP-01 & V55->V56 v17.0.0 upgrade verification: verifies both clean upgrade to V56 and lossless migration of
 * existing V55 test_plan_* data (500-char display_name, manual & automated cases, stale revision state/waiver cleanup,
 * eager milestone summary backfill, Stage 2 FK-safe PK renumbering, and least-privilege application account grants).
 */
@ExtendWith(LedgerDatabaseExtension.class)
class TestCaseUpgradeTest {

    private static final Instant T0 = Instant.parse("2026-12-12T10:00:00Z");

    /** The v17 test & OAuth tables and exact least-privilege rights granted to the application account. */
    private static final Map<String, List<String>> RIGHTS = Map.ofEntries(
            Map.entry("test_case_seq", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_case", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_case_milestone", List.of("DELETE", "INSERT", "SELECT", "UPDATE")),
            Map.entry("test_case_alias", List.of("INSERT", "SELECT")),
            Map.entry("test_selector", List.of("DELETE", "INSERT", "SELECT")),
            Map.entry("test_scope_member", List.of("DELETE", "INSERT", "SELECT")),
            Map.entry("test_run", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_run_shard", List.of("INSERT", "SELECT")),
            Map.entry("test_result", List.of("INSERT", "SELECT")),
            Map.entry("test_case_state", List.of("DELETE", "INSERT", "SELECT", "UPDATE")),
            Map.entry("test_ms_summary", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_case_waiver", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_completion_waiver", List.of("INSERT", "SELECT")),
            Map.entry("test_ingest", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_ingest_file", List.of("DELETE", "INSERT", "SELECT")),
            Map.entry("test_ci_token", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_oidc_trust", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_oidc_jti", List.of("DELETE", "INSERT", "SELECT")),
            Map.entry("test_ci_exchange", List.of("DELETE", "INSERT", "SELECT", "UPDATE")),
            Map.entry("oauth_setting", List.of("SELECT", "UPDATE")),
            Map.entry("oauth_key_request", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("oauth_pending_consent", List.of("DELETE", "INSERT", "SELECT", "UPDATE")));

    @TempDir
    Path temp;

    private Path shippedFilesUpTo(int version) {
        return SchemaFiles.shippedUpTo(temp.resolve("up-to-" + version), version);
    }

    private static SchemaMigrator migrator(DataSource owner, String schema, Path files) {
        return TestSchemaServices.migrator(owner, new SchemaProperties(files.toUri().toString(), true, schema),
                Clock.fixed(T0, ZoneOffset.UTC));
    }

    private static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        return QueryRows.rights(owner, schema, account);
    }

    @Test
    @DisplayName("TCM-UP-01 / V55->V56: upgrades live V55 test_plan data losslessly, cleans stale revision states/waivers, runs Stage 2 PK renumbering, and grants exact v17 app-account privileges")
    void upgradeFromV55ToV56WithLiveDataAndBackfill() {
        try (UpgradeSchema schema = UpgradeSchema.at(55)) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);

            Timestamp ts = Timestamp.from(T0);
            jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, next_tc_no, next_tp_no, next_tr_no, "
                    + "version, created_by) VALUES ('up-a', 'UPA', 'Up A', 'Up A', 1, 3, 2, 2, 1, 'user:owner')").update();
            jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                    + "VALUES ('ms-1', 'up-a', '16.1.0', 'active ms', 'ACTIVE', 1), "
                    + "('ms-empty', 'up-a', '17.0.0', 'empty ms', 'ACTIVE', 2)").update();

            String longDisplay = "Very long V55 display name " + "x".repeat(420);
            String k1 = "org.veridger.UnitA.testOne()";
            String k2 = "org.veridger.SecB.testTwo()";
            String k3 = "manual:check-login";
            String h1 = Sha256.ofText(k1).hex();
            String h2 = Sha256.ofText(k2).hex();
            String h3 = Sha256.ofText(k3).hex();

            jdbc.sql("INSERT INTO test_case (id, project_id, case_no, case_key, key_hash, framework, display_name, "
                    + "source_path, case_tags, first_rev_id, state, created_by, created_at) VALUES "
                    + "('UPA-TC-000001', 'up-a', 1, :k1, :h1, 'junit5', :longName, 'src/test/UnitA.java', 'unit', 'UPA-TP-0001', 'ACTIVE', 'claude:a', :ts), "
                    + "('UPA-TC-000002', 'up-a', 2, :k2, :h2, 'junit5', 'Sec check', 'src/test/SecurityTest.java', 'sec', 'UPA-TP-0001', 'ACTIVE', 'claude:a', :ts), "
                    + "('UPA-TC-000003', 'up-a', 3, :k3, :h3, NULL, NULL, NULL, NULL, 'MANUAL', 'ACTIVE', 'claude:a', :ts)")
                    .param("k1", k1).param("h1", h1).param("longName", longDisplay)
                    .param("k2", k2).param("h2", h2).param("k3", k3).param("h3", h3).param("ts", ts).update();

            jdbc.sql("INSERT INTO test_plan_rev (id, project_id, milestone_id, rev_no, parent_rev_id, manifest_sha256, "
                    + "source_ref, member_count, added_count, removed_count, renamed_count, disabled_count, state, "
                    + "held_reason, created_by, created_at) VALUES "
                    + "('UPA-TP-0001', 'up-a', 'ms-1', 1, NULL, :s1, 'r1', 2, 2, 0, 0, 0, 'PUBLISHED', NULL, 'claude:a', :ts), "
                    + "('UPA-TP-0002', 'up-a', 'ms-1', 2, 'UPA-TP-0001', :s2, 'r2', 2, 1, 1, 0, 0, 'PUBLISHED', NULL, 'claude:a', :ts)")
                    .param("s1", "1".repeat(64)).param("s2", "2".repeat(64)).param("ts", ts).update();

            // Rev 1 had TC-1, TC-2; Rev 2 (head, head_seq=2, publish_seq=5) has TC-1 (enabled) and TC-3 (disabled)
            jdbc.sql("INSERT INTO test_plan_member (rev_id, case_id, disabled_flag) VALUES "
                    + "('UPA-TP-0001', 'UPA-TC-000001', 0), ('UPA-TP-0001', 'UPA-TC-000002', 0), "
                    + "('UPA-TP-0002', 'UPA-TC-000001', 0), ('UPA-TP-0002', 'UPA-TC-000003', 1)").update();
            jdbc.sql("INSERT INTO test_plan_head (project_id, milestone_id, head_rev_id, head_seq, publish_seq, version) "
                    + "VALUES ('up-a', 'ms-1', 'UPA-TP-0002', 2, 5, 4)").update();
            jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, head_rev_id, member_count, pass_count, "
                    + "fail_count, not_run_count, waived_count, publish_seq) "
                    + "VALUES ('up-a', 'ms-1', 'UPA-TP-0002', 1, 1, 0, 0, 0, 5)").update();

            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, plan_rev_id, run_key, params_sha256, "
                    + "source, expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, "
                    + "flaky_count, created_by, created_at, published_at, version) VALUES "
                    + "('UPA-TR-0001', 'up-a', 'ms-1', 1, 'UPA-TP-0001', 'rk-1', :s1, 'LOCAL', 1, 'PUBLISHED', 1, 1, 0, 0, 0, 0, 'claude:a', :ts, :ts, 1), "
                    + "('UPA-TR-0002', 'up-a', 'ms-1', 2, 'UPA-TP-0002', 'rk-2', :s2, 'LOCAL', 1, 'PUBLISHED', 5, 1, 0, 0, 0, 0, 'claude:a', :ts, :ts, 1)")
                    .param("s1", "a".repeat(64)).param("s2", "b".repeat(64)).param("ts", ts).update();
            jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) VALUES "
                    + "('UPA-TR-0001', 'UPA-TC-000002', 1, 'PASS', 0, 1), "
                    + "('UPA-TR-0002', 'UPA-TC-000001', 1, 'PASS', 0, 1)").update();

            // TC-1 valid head state (seq=5 > head_seq=2); TC-2 stale rev1 state (must be dropped in V56!)
            jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, plan_rev_id, outcome, flaky_flag, "
                    + "last_run_id, publish_seq, result_at) VALUES "
                    + "('up-a', 'ms-1', 'UPA-TC-000001', 'UPA-TP-0002', 'PASS', 0, 'UPA-TR-0002', 5, :ts), "
                    + "('up-a', 'ms-1', 'UPA-TC-000002', 'UPA-TP-0001', 'PASS', 0, 'UPA-TR-0001', 1, :ts)")
                    .param("ts", ts).update();

            // Stale REQUESTED waiver on rev1 (must become EXPIRED with decided_by/decided_at filled!) + valid APPROVED on rev2
            jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, plan_rev_id, waiver_kind, "
                    + "reason, state, requested_by, requested_at, decided_by, decided_at, decide_reason, version) VALUES "
                    + "('w-stale', 'up-a', 'ms-1', 'UPA-TC-000002', 'UPA-TP-0001', 'FAIL', 'old', 'REQUESTED', 'claude:a', :ts, NULL, NULL, NULL, 0), "
                    + "('w-valid', 'up-a', 'ms-1', 'UPA-TC-000001', 'UPA-TP-0002', 'FLAKY', 'ok', 'APPROVED', 'claude:a', :ts, 'user:owner', :ts, 'fine', 1)")
                    .param("ts", ts).update();

            jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id, rev_id) "
                    + "VALUES ('ISSUE', 'UPA-I-0001', 'UPA-TC-000001', 'up-a', 'ms-1', 'UPA-TP-0002'), "
                    + "('ISSUE', 'UPA-I-0001', 'UPA-TC-000002', 'up-a', 'ms-1', 'UPA-TP-0001')").update();
            jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, rev_id) "
                    + "VALUES ('up-a', 'UPA-TC-000002', 'UPA-TC-000001', 'UPA-TP-0002')").update();

            // Apply V56
            assertThat(migrator(owner, schema.name(), shippedFilesUpTo(56)).migrate()).containsExactly(56);

            // Verify 8 TEST_CASE_KIND seeds and dropped test_plan_* tables
            assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'TEST_CASE_KIND' ORDER BY sort_order")
                    .query(String.class).list())
                    .containsExactly("UNIT", "INT", "E2E", "SEC", "UI", "CLI", "MIG", "MANUAL");
            for (String dropped : List.of("test_plan_rev", "test_plan_decision", "test_plan_head", "test_plan_member",
                    "test_plan_diff")) {
                assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = :s AND table_name = :t")
                        .param("s", schema.name()).param("t", dropped).query(Integer.class).single()).isZero();
            }

            // Stale rev1 state & scope dropped; stale waiver expired; eager empty milestone summary created
            assertThat(jdbc.sql("SELECT case_id FROM test_case_state").query(String.class).list())
                    .containsExactly("UPA-TC-000001");
            assertThat(jdbc.sql("SELECT case_id FROM test_scope_member").query(String.class).list())
                    .containsExactly("UPA-TC-000001");
            assertThat(jdbc.sql("SELECT state FROM test_case_waiver WHERE id = 'w-stale'").query(String.class).single())
                    .isEqualTo("EXPIRED");
            assertThat(jdbc.sql("SELECT state FROM test_case_waiver WHERE id = 'w-valid'").query(String.class).single())
                    .isEqualTo("APPROVED");
            assertThat(jdbc.sql("SELECT milestone_id FROM test_ms_summary ORDER BY milestone_id").query(String.class).list())
                    .containsExactly("ms-1", "ms-empty");
            assertThat(jdbc.sql("SELECT linked_seq FROM test_case_milestone WHERE case_id = 'UPA-TC-000001'")
                    .query(Long.class).single()).isEqualTo(2L);

            // Stage 2 FK-safe backfill: renumber UPA-TC-000001..3 -> UPA-TC-UNIT-0001, UPA-TC-SEC-0001, UPA-TC-MANUAL-0001
            TestCaseV17BackfillRepository backfill = new TestCaseV17BackfillRepository(jdbc, new SqlBuilder(owner));
            assertThat(backfill.projectsNeedingBackfill()).containsExactly(new TestCaseV17BackfillRepository.ProjectRef("up-a", "UPA"));
            List<TestCaseRepository.Case> oldCases = backfill.unmigratedCases("up-a");
            assertThat(oldCases).hasSize(3);
            backfill.renumberCase(oldCases.get(0), "UPA-TC-UNIT-0001", "UNIT", 1,
                    TestCaseText.clipTitle(oldCases.get(0).purpose()), TestCaseText.clipPurpose(oldCases.get(0).purpose()));
            backfill.renumberCase(oldCases.get(1), "UPA-TC-SEC-0001", "SEC", 1,
                    TestCaseText.clipTitle(oldCases.get(1).purpose()), TestCaseText.clipPurpose(oldCases.get(1).purpose()));
            backfill.renumberCase(oldCases.get(2), "UPA-TC-MANUAL-0001", "MANUAL", 1,
                    TestCaseText.clipTitle(oldCases.get(2).purpose()), TestCaseText.clipPurpose(oldCases.get(2).purpose()));
            backfill.syncKindSeq("up-a", "UNIT", 1);
            backfill.syncKindSeq("up-a", "SEC", 1);
            backfill.syncKindSeq("up-a", "MANUAL", 1);

            assertThat(backfill.projectsNeedingBackfill()).isEmpty();
            assertThat(jdbc.sql("SELECT id FROM test_case ORDER BY case_no").query(String.class).list())
                    .containsExactly("UPA-TC-UNIT-0001", "UPA-TC-SEC-0001", "UPA-TC-MANUAL-0001");
            assertThat(jdbc.sql("SELECT title FROM test_case WHERE id = 'UPA-TC-UNIT-0001'").query(String.class).single())
                    .hasSize(300);
            assertThat(jdbc.sql("SELECT purpose FROM test_case WHERE id = 'UPA-TC-UNIT-0001'").query(String.class).single())
                    .isEqualTo(longDisplay);
            assertThat(jdbc.sql("SELECT prior_id FROM test_case WHERE id = 'UPA-TC-UNIT-0001'").query(String.class).single())
                    .isEqualTo("UPA-TC-000001");
            assertThat(jdbc.sql("SELECT case_id FROM test_case_state").query(String.class).list())
                    .containsExactly("UPA-TC-UNIT-0001");
            assertThat(jdbc.sql("SELECT old_case_id || '->' || new_case_id FROM test_case_alias").query(String.class).list())
                    .containsExactly("UPA-TC-SEC-0001->UPA-TC-UNIT-0001");

            // Check receipt operation includes TEST_CASE_SAVE & RELATION_KIND reserves test_case_milestone
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO common_code (code_group, code, name_ko, name_en, sort_order, state, created_by) "
                    + "VALUES ('RELATION_KIND', 'test_case_milestone', 'x', 'x', 99, 'ACTIVE', 'user:owner')").update())
                    .isInstanceOf(DataIntegrityViolationException.class);
            List<String> operations = jdbc.sql("SELECT pg_get_constraintdef(oid) FROM pg_constraint "
                    + "WHERE conname = 'ck_receipt_operation' AND connamespace = (SELECT oid FROM pg_namespace "
                    + "WHERE nspname = :schema)").param("schema", schema.name()).query(String.class).list();
            assertThat(operations).singleElement().asString().contains("'TEST_CASE_SAVE'");

            // Least-privilege grants after V56 rebuild
            String account = TestDatabase.shared().settings().appUser();
            schema.allowUsage(account);
            TestSchemaServices.grants(owner).apply(account);
            Map<String, TreeSet<String>> granted = rights(jdbc, schema.name(), account);
            RIGHTS.forEach((table, expected) -> assertThat(granted.get(table)).as(table).containsExactlyElementsOf(expected));
        }
    }

    @Test
    @DisplayName("V56 pre-checks (run by the files of 17.0.2, the release that applies V56) refuse every blank-key, unknown-project, and cross-project violation with SCHEMA_DATA_CONFLICT without altering schema_history or tables")
    void v56PreChecksRefuseEveryCorruptedOrCrossProjectShapeWithoutTouchingSchema() {
        // 18.x refuses a database below V56 that holds data (UpgradePath), so V56 meets data only under the files of 17.x
        Path all = shippedFilesUpTo(56);
        try (UpgradeSchema schema = UpgradeSchema.at(55)) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);

            Timestamp ts = Timestamp.from(T0);
            jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, next_tc_no, next_tp_no, next_tr_no, "
                    + "version, created_by) VALUES "
                    + "('p1', 'PONE', 'Project One', 'Project One', 1, 2, 1, 1, 1, 'user:owner'), "
                    + "('p2', 'PTWO', 'Project Two', 'Project Two', 1, 1, 1, 1, 1, 'user:owner')").update();
            jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) VALUES "
                    + "('m1', 'p1', '1.0', NULL, 'ACTIVE', 1), ('m2', 'p2', '1.0', NULL, 'ACTIVE', 1)").update();
            String h1 = Sha256.ofText("p1::k1").hex();
            String h2 = Sha256.ofText("p2::k2").hex();
            jdbc.sql("INSERT INTO test_case (id, project_id, case_no, case_key, key_hash, framework, display_name, "
                    + "first_rev_id, state, created_by, created_at) VALUES "
                    + "('PONE-TC-000001', 'p1', 1, 'p1::k1', :h1, 'junit5', 'P1 Case', 'PONE-TP-0001', 'ACTIVE', 'claude:a', :ts), "
                    + "('PTWO-TC-000001', 'p2', 1, 'p2::k2', :h2, 'junit5', 'P2 Case', 'PTWO-TP-0001', 'ACTIVE', 'claude:a', :ts)")
                    .param("h1", h1).param("h2", h2).param("ts", ts).update();
            jdbc.sql("INSERT INTO test_plan_rev (id, project_id, milestone_id, rev_no, parent_rev_id, manifest_sha256, "
                    + "source_ref, member_count, added_count, removed_count, renamed_count, disabled_count, state, "
                    + "created_by, created_at) VALUES "
                    + "('PONE-TP-0001', 'p1', 'm1', 1, NULL, :s1, 'r1', 1, 1, 0, 0, 0, 'PUBLISHED', 'claude:a', :ts)")
                    .param("s1", "1".repeat(64)).param("ts", ts).update();
            jdbc.sql("INSERT INTO test_plan_head (project_id, milestone_id, head_rev_id, head_seq, publish_seq, version) "
                    + "VALUES ('p1', 'm1', 'PONE-TP-0001', 1, 2, 1)").update();
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, plan_rev_id, run_key, params_sha256, "
                    + "source, expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, "
                    + "flaky_count, created_by, created_at, published_at, version) VALUES "
                    + "('PONE-TR-0001', 'p1', 'm1', 1, 'PONE-TP-0001', 'rk1', :s1, 'LOCAL', 1, 'PUBLISHED', 2, 1, 0, 0, 0, 0, 'claude:a', :ts, :ts, 1)")
                    .param("s1", "2".repeat(64)).param("ts", ts).update();

            List<Map.Entry<String, Runnable[]>> scenarios = List.of(
                    Map.entry("test_case.blank_key", new Runnable[] {
                            () -> jdbc.sql("UPDATE test_case SET case_key = '   ' WHERE id = 'PONE-TC-000001'").update(),
                            () -> jdbc.sql("UPDATE test_case SET case_key = 'p1::k1' WHERE id = 'PONE-TC-000001'").update()
                    }),
                    Map.entry("test_plan_head.other_project", new Runnable[] {
                            () -> jdbc.sql("INSERT INTO test_plan_head (project_id, milestone_id, head_rev_id, head_seq, publish_seq, version) "
                                    + "VALUES ('p1', 'm2', NULL, 0, 0, 0)").update(),
                            () -> jdbc.sql("DELETE FROM test_plan_head WHERE project_id = 'p1' AND milestone_id = 'm2'").update()
                    }),
                    Map.entry("test_run.other_project", new Runnable[] {
                            () -> jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, plan_rev_id, run_key, params_sha256, "
                                    + "source, expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, "
                                    + "flaky_count, created_by, created_at, version) VALUES "
                                    + "('PONE-TR-0099', 'p1', 'm2', 99, 'PONE-TP-0001', 'rk99', :s, 'LOCAL', 1, 'OPEN', NULL, 0, 0, 0, 0, 0, 'claude:a', :ts, 0)")
                                    .param("s", "9".repeat(64)).param("ts", ts).update(),
                            () -> jdbc.sql("DELETE FROM test_run WHERE id = 'PONE-TR-0099'").update()
                    }),
                    Map.entry("test_case_waiver.other_project", new Runnable[] {
                            () -> jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, plan_rev_id, waiver_kind, "
                                    + "reason, state, requested_by, requested_at, version) VALUES "
                                    + "('w-other-ms', 'p1', 'm2', 'PONE-TC-000001', 'PONE-TP-0001', 'FAIL', 'r', 'REQUESTED', 'claude:a', :ts, 0)")
                                    .param("ts", ts).update(),
                            () -> jdbc.sql("DELETE FROM test_case_waiver WHERE id = 'w-other-ms'").update()
                    }),
                    Map.entry("test_plan_member.case_other_project", new Runnable[] {
                            () -> jdbc.sql("INSERT INTO test_plan_member (rev_id, case_id, disabled_flag) VALUES ('PONE-TP-0001', 'PTWO-TC-000001', 0)").update(),
                            () -> jdbc.sql("DELETE FROM test_plan_member WHERE rev_id = 'PONE-TP-0001' AND case_id = 'PTWO-TC-000001'").update()
                    }),
                    Map.entry("test_scope_member.case_other_project", new Runnable[] {
                            () -> {
                                jdbc.sql("INSERT INTO test_plan_member (rev_id, case_id, disabled_flag) VALUES ('PONE-TP-0001', 'PTWO-TC-000001', 0)").update();
                                jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id, rev_id) "
                                        + "VALUES ('ISSUE', 'PONE-I-0001', 'PTWO-TC-000001', 'p1', 'm1', 'PONE-TP-0001')").update();
                            },
                            () -> {
                                jdbc.sql("DELETE FROM test_scope_member WHERE owner_id = 'PONE-I-0001'").update();
                                jdbc.sql("DELETE FROM test_plan_member WHERE rev_id = 'PONE-TP-0001' AND case_id = 'PTWO-TC-000001'").update();
                            }
                    }),
                    Map.entry("test_case_state.case_other_project", new Runnable[] {
                            () -> {
                                jdbc.sql("INSERT INTO test_plan_member (rev_id, case_id, disabled_flag) VALUES ('PONE-TP-0001', 'PTWO-TC-000001', 0)").update();
                                jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, plan_rev_id, outcome, flaky_flag, "
                                        + "last_run_id, publish_seq, result_at) VALUES "
                                        + "('p1', 'm1', 'PTWO-TC-000001', 'PONE-TP-0001', 'PASS', 0, 'PONE-TR-0001', 2, :ts)")
                                        .param("ts", ts).update();
                            },
                            () -> {
                                jdbc.sql("DELETE FROM test_case_state WHERE case_id = 'PTWO-TC-000001'").update();
                                jdbc.sql("DELETE FROM test_plan_member WHERE rev_id = 'PONE-TP-0001' AND case_id = 'PTWO-TC-000001'").update();
                            }
                    }),
                    Map.entry("test_case_waiver.case_other_project", new Runnable[] {
                            () -> jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, plan_rev_id, waiver_kind, "
                                    + "reason, state, requested_by, requested_at, version) VALUES "
                                    + "('w-other-case', 'p1', 'm1', 'PTWO-TC-000001', 'PONE-TP-0001', 'FAIL', 'r', 'REQUESTED', 'claude:a', :ts, 0)")
                                    .param("ts", ts).update(),
                            () -> jdbc.sql("DELETE FROM test_case_waiver WHERE id = 'w-other-case'").update()
                    }),
                    // the keys of V56 hold the case id alone: an alias of p1 that names a case of p2 would be carried, and the
                    // renumbering of p2 would then fail on it
                    Map.entry("test_case_alias.case_other_project", new Runnable[] {
                            () -> jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, rev_id) "
                                    + "VALUES ('p1', 'PTWO-TC-000001', 'PONE-TC-000001', 'PONE-TP-0001')").update(),
                            () -> jdbc.sql("DELETE FROM test_case_alias WHERE rev_id = 'PONE-TP-0001'").update()
                    }));

            int historyRows = jdbc.sql("SELECT COUNT(*) FROM schema_history").query(Integer.class).single();
            for (var scenario : scenarios) {
                String checkName = scenario.getKey();
                scenario.getValue()[0].run();
                try {
                    assertThatThrownBy(() -> migrator(owner, schema.name(), all).migrate())
                            .as("V56 pre-check %s must refuse migration", checkName)
                            .isInstanceOfSatisfying(org.veridger.domain.error.InfrastructureException.class, e -> {
                                assertThat(e.code()).isEqualTo(org.veridger.domain.error.InfrastructureCode.SCHEMA_DATA_CONFLICT);
                                assertThat(e.args()).anyMatch(arg -> arg.contains(checkName + "=1"));
                            });
                    assertThat(jdbc.sql("SELECT MAX(version) FROM schema_history WHERE outcome = 'SUCCEEDED'")
                            .query(Integer.class).single()).isEqualTo(55);
                    assertThat(jdbc.sql("SELECT COUNT(*) FROM schema_history").query(Integer.class).single())
                            .as("a refused file is no attempt: no FAILED row is added").isEqualTo(historyRows);
                    assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = :s AND table_name = 'test_plan_rev'")
                            .param("s", schema.name()).query(Integer.class).single()).isOne();
                } finally {
                    scenario.getValue()[1].run();
                }
            }

            // Also test test_case.unknown_project by dropping the V55 FK constraint as an unconstrained legacy table would allow
            jdbc.sql("ALTER TABLE test_case DROP CONSTRAINT fk_test_case_project").update();
            jdbc.sql("INSERT INTO test_case (id, project_id, case_no, case_key, key_hash, framework, display_name, "
                    + "first_rev_id, state, created_by, created_at) VALUES "
                    + "('ORPH-TC-000001', 'ghost-proj', 1, 'ghost::k1', :h, 'junit5', 'Ghost', 'ORPH-TP-0001', 'ACTIVE', 'claude:a', :ts)")
                    .param("h", Sha256.ofText("ghost::k1").hex()).param("ts", ts).update();
            assertThatThrownBy(() -> migrator(owner, schema.name(), all).migrate())
                    .isInstanceOfSatisfying(org.veridger.domain.error.InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(org.veridger.domain.error.InfrastructureCode.SCHEMA_DATA_CONFLICT);
                        assertThat(e.args()).anyMatch(arg -> arg.contains("test_case.unknown_project=1"));
                    });
            assertThat(jdbc.sql("SELECT MAX(version) FROM schema_history WHERE outcome = 'SUCCEEDED'")
                    .query(Integer.class).single()).isEqualTo(55);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM schema_history").query(Integer.class).single()).isEqualTo(historyRows);
        }
    }

    @Test
    @DisplayName("V59 keys an alias by its project and refuses blank texts: an alias of another project's case or a case whose "
            + "title is only blanks stops the run before the file, without a history row; after it, the keys refuse both")
    void v59RefusesCrossProjectAliasesAndBlankTextsBeforeItRuns() {
        try (UpgradeSchema schema = UpgradeSchema.at(58)) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            Timestamp ts = Timestamp.from(T0);
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES "
                    + "('p1', 'PONE', 'One', 1, 'user:owner'), ('p2', 'PTWO', 'Two', 1, 'user:owner')")
                    .update();
            String insertCase = "INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, "
                    + "test_ref_key, state, version, created_by, created_at, updated_by, updated_at) VALUES "
                    + "(:id, :project, 'UNIT', :no, :no, :title, 'purpose', :key, 'ACTIVE', 0, 'claude:a', :ts, 'claude:a', :ts)";
            for (String[] row : new String[][] {{"PONE-TC-UNIT-0001", "p1", "1"}, {"PONE-TC-UNIT-0002", "p1", "2"},
                    {"PTWO-TC-UNIT-0001", "p2", "1"}}) {
                jdbc.sql(insertCase).param("id", row[0]).param("project", row[1]).param("no", Integer.parseInt(row[2]))
                        .param("title", "Title " + row[0]).param("key", "key:" + row[0]).param("ts", ts).update();
            }
            Path all = shippedFilesUpTo(Integer.MAX_VALUE);
            int historyRows = jdbc.sql("SELECT COUNT(*) FROM schema_history").query(Integer.class).single();

            jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                    + "VALUES ('p1', 'PTWO-TC-UNIT-0001', 'PONE-TC-UNIT-0001', 'claude:a', :ts)").param("ts", ts).update();
            jdbc.sql("UPDATE test_case SET title = '   ' WHERE id = 'PONE-TC-UNIT-0002'").update();
            assertThatThrownBy(() -> migrator(owner, schema.name(), all).migrate())
                    .isInstanceOfSatisfying(org.veridger.domain.error.InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(org.veridger.domain.error.InfrastructureCode.SCHEMA_DATA_CONFLICT);
                        assertThat(e.args()).anyMatch(arg -> arg.contains("test_case_alias.case_other_project=1"))
                                .anyMatch(arg -> arg.contains("test_case.blank_text=1"));
                    });
            assertThat(jdbc.sql("SELECT COUNT(*) FROM schema_history").query(Integer.class).single()).isEqualTo(historyRows);

            jdbc.sql("DELETE FROM test_case_alias").update();
            jdbc.sql("UPDATE test_case SET title = 'Title' WHERE id = 'PONE-TC-UNIT-0002'").update();
            assertThat(migrator(owner, schema.name(), all).migrate()).contains(59);
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, "
                    + "recorded_at) VALUES ('p1', 'PTWO-TC-UNIT-0001', 'PONE-TC-UNIT-0001', 'claude:a', :ts)")
                    .param("ts", ts).update()).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.sql("UPDATE test_case SET purpose = '  ' WHERE id = 'PONE-TC-UNIT-0001'").update())
                    .isInstanceOf(DataIntegrityViolationException.class);
            jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                    + "VALUES ('p1', 'PONE-TC-UNIT-0002', 'PONE-TC-UNIT-0001', 'claude:a', :ts)").param("ts", ts).update();
        }
    }
}
