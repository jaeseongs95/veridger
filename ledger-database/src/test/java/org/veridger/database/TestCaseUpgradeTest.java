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
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * TCM-UP-01: the upgrade of a database of 15.0 (with the project attributes of 15.1) to the schema of test cases (V44 to V48),
 * holding projects, issues, history rows and grants. Nothing that was there changes, every project numbers its first test case,
 * plan revision and run 1, the restated CHECK lists accept every earlier value and the new ones, and the application account
 * gets exactly the rights of the grant template on the new tables after the grant step.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class TestCaseUpgradeTest {

    private static final Instant T0 = Instant.parse("2026-12-12T10:00:00Z");

    /** The new tables and the rights of the application account on each (written-once tables get no UPDATE or DELETE). */
    private static final Map<String, List<String>> RIGHTS = Map.ofEntries(
            Map.entry("test_case", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_plan_rev", List.of("INSERT", "SELECT")),
            Map.entry("test_plan_decision", List.of("INSERT", "SELECT")),
            Map.entry("test_plan_head", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_plan_member", List.of("INSERT", "SELECT")),
            Map.entry("test_plan_diff", List.of("INSERT", "SELECT")),
            Map.entry("test_case_alias", List.of("INSERT", "SELECT")),
            Map.entry("test_selector", List.of("DELETE", "INSERT", "SELECT")),
            Map.entry("test_scope_member", List.of("DELETE", "INSERT", "SELECT")),
            Map.entry("test_run", List.of("INSERT", "SELECT", "UPDATE")),
            Map.entry("test_run_shard", List.of("INSERT", "SELECT")),
            Map.entry("test_result", List.of("INSERT", "SELECT")),
            Map.entry("test_case_state", List.of("INSERT", "SELECT", "UPDATE")),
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

    private static int versionOf(String name) throws IOException {
        return files().stream().filter(file -> file.fileName().contains(name)).findFirst().orElseThrow().version();
    }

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

    private static void seed(JdbcClient jdbc) {
        Timestamp ts = Timestamp.from(T0);
        for (String project : List.of("up-a", "up-b")) {
            jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by) "
                    + "VALUES (:id, :code, :id, :id, 1, 3, 'user:owner')").param("id", project)
                    .param("code", project.replace("-", "").toUpperCase(java.util.Locale.ROOT)).update();
        }
        jdbc.sql("""
                INSERT INTO issue (id, project_id, title, category, severity, status, symptom, root_cause, version,
                                   created_at, updated_at, created_by)
                VALUES ('UPA-I-0001', 'up-a', 'Done before', 'BUG', 'HIGH', 'RESOLVED', 'sym', 'cause', 4, :ts, :ts, 'claude:a')
                """).param("ts", ts).update();
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, active_key) "
                + "VALUES (101, 'claude:a', 'up-a', 'DELIVERABLE', 'user:owner', :ts, 'claude:a|up-a|deliverable')")
                .param("ts", ts).update();
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, operation_key) VALUES (1, :ts, 'claude:a', 'ledger_author', 'DECLARED', 'ISSUE', 'UPA-I-0001', "
                + "'CREATE', '{}', 'a reason of length', '11111111-1111-1111-1111-111111111111')").param("ts", ts).update();
    }

    private static List<String> rows(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query((rs, n) -> {
            StringBuilder row = new StringBuilder();
            for (int c = 1; c <= rs.getMetaData().getColumnCount(); c++) {
                row.append(rs.getMetaData().getColumnName(c)).append('=').append(rs.getString(c)).append(',');
            }
            return row.toString();
        }).list();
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
    @DisplayName("TCM-UP-01: a 15.0 database migrates to the test case schema with its rows unchanged, the counters of test cases at 0, the restated CHECK lists open to old and new values, and the template rights on the new tables after the grant step")
    void upgrade() throws IOException {
        int before = versionOf("code_attr_project_attr");
        int after = versionOf("test_checks");
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(before)).migrate()).endsWith(before);
            seed(jdbc);
            List<String> issues = rows(jdbc, "SELECT * FROM issue ORDER BY id");
            List<String> history = rows(jdbc, "SELECT * FROM history ORDER BY id");
            List<String> grants = rows(jdbc, "SELECT * FROM session_grant ORDER BY id");
            List<String> projects = rows(jdbc, "SELECT id, code, title, version, next_issue_no FROM project ORDER BY id");

            assertThat(migrator(owner, shippedFilesUpTo(after)).migrate()).hasSize(after - before).endsWith(after);

            assertThat(rows(jdbc, "SELECT * FROM issue ORDER BY id")).isEqualTo(issues);
            assertThat(rows(jdbc, "SELECT * FROM history ORDER BY id")).isEqualTo(history);
            assertThat(rows(jdbc, "SELECT * FROM session_grant ORDER BY id")).isEqualTo(grants);
            assertThat(rows(jdbc, "SELECT id, code, title, version, next_issue_no FROM project ORDER BY id")).isEqualTo(projects);
            assertThat(rows(jdbc, "SELECT next_tc_no, next_tp_no, next_tr_no FROM project ORDER BY id"))
                    .containsOnly("next_tc_no=0,next_tp_no=0,next_tr_no=0,");
            for (String table : RIGHTS.keySet()) {
                if ("test_completion_waiver".equals(table) || table.startsWith("test_ci_")
                        || table.startsWith("test_oidc_") || table.startsWith("oauth_")) {
                    continue;
                }
                assertThat(jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single()).as(table).isZero();
            }

            Timestamp ts = Timestamp.from(T0);
            long id = 10;
            for (String entity : List.of("ISSUE", "SPEC", "TASK", "CRITERION", "DELIVERABLE", "ISSUE_TASK", "ISSUE_SPEC",
                    "SPEC_TASK", "ISSUE_RELATION", "CRITERION_LINK", "ISSUE_CASE", "MILESTONE", "ADR", "ADR_LINK",
                    "VERIFICATION", "TEST_CASE", "TEST_PLAN", "TEST_RUN", "TEST_SCOPE")) {
                jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                        + "changes, reason, operation_key) VALUES (:id, :ts, 'claude:a', 'ledger_author', 'DECLARED', :e, 'X', "
                        + "'CREATE', '{}', 'a reason of length', :key)").param("id", id).param("ts", ts).param("e", entity)
                        .param("key", "op-" + id++).update();
            }
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, "
                    + "entity, entity_id, op, changes, reason, operation_key) VALUES (99, :ts, 'claude:a', 'ledger_author', "
                    + "'DECLARED', 'TEST_NOTHING', 'X', 'CREATE', '{}', 'a reason of length', 'op-99')").param("ts", ts)
                    .update()).isInstanceOf(DataIntegrityViolationException.class);
            id = 200;
            for (String scope : List.of("ISSUE", "SPEC", "TASK", "DELIVERABLE", "VERIFY", "ISSUE_CREATE", "ISSUE_UPDATE",
                    "SPEC_CREATE", "SPEC_UPDATE", "TASK_CREATE", "TASK_UPDATE", "CRITERION_CREATE", "CRITERION_UPDATE",
                    "DELIVERABLE_ADD", "DELIVERABLE_EDIT", "MILESTONE_CREATE", "MILESTONE_UPDATE", "ADR_CREATE", "ADR_UPDATE",
                    "VERIFICATION_REC", "TEST_SYNC", "TEST_UPLOAD", "TEST_SCOPE", "TEST_REVIEW")) {
                jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, "
                        + "active_key) VALUES (:id, 'claude:b', 'up-b', :s, 'user:owner', :ts, :k)").param("id", id)
                        .param("s", scope).param("ts", ts).param("k", "k" + id++).update();
            }
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, "
                    + "granted_by, granted_at, active_key) VALUES (299, 'claude:b', 'up-b', 'TEST_NOTHING', 'user:owner', :ts, "
                    + "'k299')").param("ts", ts).update()).isInstanceOf(DataIntegrityViolationException.class);
            List<String> operations = jdbc.sql("SELECT pg_get_constraintdef(oid) FROM pg_constraint "
                    + "WHERE conname = 'ck_receipt_operation' AND connamespace = (SELECT oid FROM pg_namespace "
                    + "WHERE nspname = :schema)").param("schema", schema.name()).query(String.class).list();
            assertThat(operations).singleElement().satisfies(text -> {
                for (String op : List.of("SAVE", "TRANSITION", "RECORD_DELIVERABLE", "RECORD_CASE", "LINK", "CORRECT",
                        "BATCH", "ADR_SAVE", "RECORD_VERIFICATION", "TEST_SYNC",
                        "TEST_RESULTS")) {
                    assertThat(text).contains("'" + op + "'");
                }
            });

            String account = TestDatabase.shared().settings().appUser();
            schema.allowUsage(account);
            for (String table : RIGHTS.keySet()) {
                assertThat(rights(jdbc, schema.name(), account)).as("no right before the grant step").doesNotContainKey(table);
            }
            migrator(owner, shippedFilesUpTo(Integer.MAX_VALUE)).migrate();
            new GrantApplier(owner).apply(account);
            Map<String, TreeSet<String>> rights = rights(jdbc, schema.name(), account);
            RIGHTS.forEach((table, expected) -> assertThat(rights.get(table)).as(table).containsExactlyElementsOf(expected));
        }
    }
}
