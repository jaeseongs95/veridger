// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;

/**
 * The upgrade over V61 on a database that holds test scopes: selectors by test name or source path become selectors by case number
 * that hold the same cases, the other selectors and every member stay (a later file writes a tag by its code), and the results of
 * earlier runs stay as they are.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class TestCaseNumbersMigrationTest {

    private static final int BEFORE = 60;
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");

    private DataSource owner;
    private DataSource app;
    private JdbcClient jdbc;
    private SchemaMigrator migrator;

    @BeforeEach
    void aLedgerBeforeTheFile(Databases databases) {
        ClonedDatabase copy = databases.newDatabaseAt(BEFORE);
        owner = Databases.tablesOf(copy);
        jdbc = JdbcClient.create(owner);
        String schema = jdbc.sql("SELECT current_schema()").query(String.class).single();
        app = new SchemaDataSource(copy.app(), schema);
        migrator = SchemaFiles.migrator(owner, schema, SchemaProperties.DEFAULT_LOCATION, T0);
    }

    /** A project with one milestone and three cases. */
    private void project() {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('a', 'PA', 'Project', 1, 'user:owner')").update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES ('a|1.0', 'a', '1.0', 1, 'ACTIVE')").update();
        for (int number = 1; number <= 3; number++) {
            jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                    + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, 'a', 'UNIT', :no, :no, 'a title', "
                    + "'a purpose', :id, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)").param("id", "a-" + number)
                    .param("no", number).param("at", UtcTime.toDb(T0)).update();
        }
    }

    private void selector(String task, int number, String mode, String kind, String pattern, String author) {
        jdbc.sql("INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, pattern_kind, "
                + "pattern, created_by, created_at) VALUES ('a', 'TASK', :task, :no, 'a|1.0', :mode, :kind, :pattern, :author, :at)")
                .param("task", task).param("no", number).param("mode", mode).param("kind", kind).param("pattern", pattern)
                .param("author", author).param("at", UtcTime.toDb(T0.plusSeconds(number))).update();
    }

    private void member(String task, String caseId) {
        jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES ('TASK', :task, :case, 'a', 'a|1.0')").param("task", task).param("case", caseId).update();
    }

    private List<String> selectors() {
        return texts("SELECT owner_id || ' ' || selector_no || ' ' || sel_mode || ' ' || pattern_kind || ' ' || pattern || ' ' "
                + "|| created_by || ' ' || milestone_id FROM test_selector ORDER BY owner_id, selector_no");
    }

    private List<String> members() {
        return texts("SELECT owner_id || ' ' || case_id FROM test_scope_member ORDER BY owner_id, case_id");
    }

    private List<String> texts(String sql) {
        return jdbc.sql(sql).query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9966")
    @Test
    @DisplayName("each kind of selector by name or path becomes the numbers of the cases in the scope, tags and kinds stay, an empty scope stays empty")
    void theScopesHoldTheSameCases() {
        project();
        for (String kind : List.of("KEY", "PREFIX", "GLOB", "PATH")) {
            selector("by-" + kind, 2, "INCLUDE", kind, "pkg.", "claude:a");
            selector("by-" + kind, 5, "EXCLUDE", "TAG", "slow", "claude:b");
            member("by-" + kind, "a-3");
            member("by-" + kind, "a-1");
        }
        selector("by-tag", 2, "INCLUDE", "TAG", "smoke", "claude:a");
        selector("by-tag", 7, "EXCLUDE", "KIND", "E2E", "claude:b");
        member("by-tag", "a-2");
        selector("empty", 1, "INCLUDE", "PREFIX", "none.", "claude:a");
        List<String> members = members();

        assertThat(migrator.migrate()).startsWith(61);

        assertThat(members()).isEqualTo(members);
        assertThat(selectors()).containsExactlyInAnyOrder(
                "by-KEY 1 INCLUDE CASE a-1 claude:a a|1.0", "by-KEY 2 INCLUDE CASE a-3 claude:a a|1.0",
                "by-PREFIX 1 INCLUDE CASE a-1 claude:a a|1.0", "by-PREFIX 2 INCLUDE CASE a-3 claude:a a|1.0",
                "by-GLOB 1 INCLUDE CASE a-1 claude:a a|1.0", "by-GLOB 2 INCLUDE CASE a-3 claude:a a|1.0",
                "by-PATH 1 INCLUDE CASE a-1 claude:a a|1.0", "by-PATH 2 INCLUDE CASE a-3 claude:a a|1.0",
                "by-tag 2 INCLUDE TAG SMOKE claude:a a|1.0", "by-tag 7 EXCLUDE KIND E2E claude:b a|1.0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9967")
    @Test
    @DisplayName("a result of an earlier run stays, without a number of parts, and the new attribute is off")
    void earlierResultsStay() {
        project();
        jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, expected_shards, state, "
                + "pass_count, fail_count, error_count, skip_count, flaky_count, created_by, created_at, version) VALUES ('r-1', 'a', "
                + "'a|1.0', 1, 'rk', :sha, 'LOCAL', 1, 'OPEN', 0, 0, 0, 0, 0, 'claude:a', :at, 0)")
                .param("sha", "b".repeat(64)).param("at", UtcTime.toDb(T0)).update();
        jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "VALUES ('r-1', 'a-1', 1, 'PASS', 0, 1)").update();

        migrator.migrate();

        assertThat(texts("SELECT case_id || ' ' || outcome || ' ' || COALESCE(part_count, -1) FROM test_result"))
                .containsExactly("a-1 PASS -1");
        assertThat(texts("SELECT val_type || ' ' || default_val || ' ' || show_when || ' ' || system_flag FROM project_attr_def "
                + "WHERE attr_name = 'test_case_id_required'")).containsExactly("FLAG N test_cases 1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9968")
    @Test
    @DisplayName("the application account reads, adds and deletes selectors after the upgrade with the rights it had before, without a new grant")
    void theApplicationAccountKeepsItsRights() throws SQLException {
        project();
        selector("by-name", 1, "INCLUDE", "KEY", "pkg.A.one()", "claude:a");
        member("by-name", "a-2");
        String account;
        try (Connection connection = app.getConnection()) {
            account = connection.getMetaData().getUserName();
        }
        for (String grant : List.of("GRANT USAGE ON SCHEMA %s TO %s", "GRANT SELECT, INSERT, DELETE ON %s.test_selector TO %s")) {
            jdbc.sql(String.format(grant, jdbc.sql("SELECT current_schema()").query(String.class).single(), account)).update();
        }

        migrator.migrate();

        JdbcClient application = JdbcClient.create(app);
        assertThat(application.sql("SELECT pattern FROM test_selector WHERE owner_id = 'by-name'").query(String.class).list())
                .containsExactly("a-2");
        assertThat(application.sql("INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, "
                + "sel_mode, pattern_kind, pattern, created_by, created_at) VALUES ('a', 'TASK', 'by-name', 2, 'a|1.0', 'INCLUDE', "
                + "'CASE', 'a-3', 'claude:a', :at)").param("at", UtcTime.toDb(T0)).update()).isEqualTo(1);
        assertThat(application.sql("DELETE FROM test_selector WHERE owner_id = 'by-name'").update()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9969")
    @Test
    @DisplayName("a ledger without test cases is upgraded")
    void anEmptyLedger() {
        assertThat(migrator.migrate()).startsWith(61);
        assertThat(selectors()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9970")
    @Test
    @DisplayName("a selector and its members that another transaction has not committed when the upgrade starts are waited for and converted")
    void aScopeWrittenWhileTheUpgradeStarts() throws Exception {
        project();
        TransactionTemplate writer = new TransactionTemplate(new DataSourceTransactionManager(owner));
        Future<List<Integer>> upgrade = writer.execute(_ -> {
            selector("late", 1, "INCLUDE", "PREFIX", "pkg.", "claude:a");
            member("late", "a-2");
            return Parallel.startBehind(jdbc, migrator::migrate);
        });

        assertThat(upgrade.get(60, TimeUnit.SECONDS)).startsWith(61);
        assertThat(selectors()).containsExactly("late 1 INCLUDE CASE a-2 claude:a a|1.0");
    }
}
