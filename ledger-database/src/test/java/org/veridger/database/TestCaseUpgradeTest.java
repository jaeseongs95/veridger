// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseV17BackfillRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseText;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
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

    private static List<MigrationFile> files() throws IOException {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
    }

    private Path shippedFilesUpTo(int version) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("up-to-" + version));
        for (MigrationFile file : files()) {
            if (file.version() <= version) {
                Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        return dir;
    }

    private static SchemaMigrator migrator(DataSource owner, Path files) {
        return TestSchemaServices.migrator(owner, new SchemaProperties(files.toUri().toString(), true, null),
                Clock.fixed(T0, ZoneOffset.UTC));
    }

    private static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        Map<String, TreeSet<String>> rights = new TreeMap<>();
        owner.sql("SELECT table_name, privilege_type FROM information_schema.role_table_grants "
                + "WHERE table_schema = :schema AND grantee = :account")
                .param("schema", schema).param("account", account)
                .query((rs, n) -> rights.computeIfAbsent(rs.getString(1), table -> new TreeSet<>()).add(rs.getString(2)))
                .list();
        return rights;
    }

    @Test
    @DisplayName("TCM-UP-01 / V55->V56: upgrades live V55 test_plan data losslessly, cleans stale revision states/waivers, runs Stage 2 PK renumbering, and grants exact v17 app-account privileges")
    void upgradeFromV55ToV56WithLiveDataAndBackfill() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(55)).migrate()).endsWith(55);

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
            assertThat(migrator(owner, shippedFilesUpTo(Integer.MAX_VALUE)).migrate()).containsExactly(56);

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
            TestCaseV17BackfillRepository backfill = new TestCaseV17BackfillRepository(jdbc);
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
            new GrantApplier(owner).apply(account);
            Map<String, TreeSet<String>> granted = rights(jdbc, schema.name(), account);
            RIGHTS.forEach((table, expected) -> assertThat(granted.get(table)).as(table).containsExactlyElementsOf(expected));
        }
    }
}
