// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.TestSql;

/**
 * The upgrade over V79 on a database that holds test scopes and links of cases to specifications ({@code V80__test_links.sql}):
 * both become links of one table, unchanged, the members of the scopes stay, and the old tables go. The drops of renumbered cases
 * and the requests to have them back move to the new numbers.
 */
@VeridgerKind("MIG")
@ExtendWith(LedgerDatabaseExtension.class)
class TestLinksMigrationTest {

    private static final int BEFORE = 79;
    private static final Instant T0 = Instant.parse("2026-12-27T00:00:00Z");

    @TempDir
    Path temp;
    private JdbcClient jdbc;
    private SchemaMigrator migrator;

    @BeforeEach
    void aLedgerBeforeTheFile(Databases databases) {
        ClonedDatabase copy = databases.newDatabaseAt(BEFORE);
        DataSource owner = Databases.tablesOf(copy);
        jdbc = TestSql.client(owner);
        String schema = jdbc.sql("SELECT current_schema()").query(String.class).single();
        migrator = SchemaFiles.migrator(owner, schema, SchemaFiles.shippedUpTo(temp.resolve("v80"), 80).toUri().toString(), T0);
    }

    /** A project with one milestone, two specifications and the cases PA-TC-UNIT-0001, PA-TC-INT-0001 and PA-TC-UNIT-0002. */
    private void project() {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('a', 'PA', 'Project', 1, 'user:owner')").update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES ('a|1.0', 'a', '1.0', 1, 'ACTIVE')").update();
        caseOf("UNIT", 1, 1);
        caseOf("INT", 1, 2);
        caseOf("UNIT", 2, 3);
        for (String spec : List.of("PA-S-0001", "PA-S-0002")) {
            jdbc.sql("INSERT INTO spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                    + "VALUES (:id, :id, 'a', 'Spec', 'PLANNED', 1, :at, :at, 'claude:a')")
                    .param("id", spec).param("at", UtcTime.toDb(T0)).update();
        }
    }

    /** A task or an issue of the project {@code projectId}, which owns selectors. */
    private void record(String table, String id, String projectId) {
        // an issue has a status and no id key; a task has a state and an id key
        boolean issue = "issue".equals(table);
        String columns = issue ? "category, severity, status" : "id_key, state";
        String values = issue ? "'BUG', 'P2', 'OPEN'" : ":id, 'PLANNED'";
        jdbc.sql("INSERT INTO " + table + " (id, project_id, title, " + columns + ", version, created_at, updated_at, "
                + "created_by) VALUES (:id, :project, 'A record', " + values + ", 1, :at, :at, 'claude:a')")
                .param("id", id).param("project", projectId).param("at", UtcTime.toDb(T0)).update();
    }

    private void caseOf(String kind, int seq, int no) {
        String id = "PA-TC-" + kind + "-000" + seq;
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, version, "
                + "created_by, created_at, updated_by, updated_at) VALUES (:id, 'a', :kind, :seq, :no, 'a title', 'a purpose', :id, "
                + "'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", id).param("kind", kind).param("seq", seq).param("no", no).param("at", UtcTime.toDb(T0)).update();
    }

    private void selector(String entity, String owner, int number, String mode, String kind, String pattern) {
        jdbc.sql(SchemaFiles.seedStatement("TestLinksMigrationTest-selector.sql"))
                .param("entity", entity).param("owner", owner).param("no", number).param("mode", mode).param("kind", kind)
                .param("pattern", pattern).param("at", UtcTime.toDb(T0)).update();
    }

    private void specLink(String spec, String caseId, int second) {
        jdbc.sql(SchemaFiles.seedStatement("TestLinksMigrationTest-spec-link.sql")).param("case", caseId)
                .param("spec", spec).param("at", UtcTime.toDb(T0.plusSeconds(second))).update();
    }

    private List<String> texts(String sql) {
        return jdbc.sql(sql).query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-0442")
    @Test
    @DisplayName("the selectors, links to a specification and members that a record left behind when it moved to another project "
            + "do not move to the new table and members, and those of the records that stayed do")
    void rowsOfARecordThatLeftItsProjectDoNotMove() {
        project();
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('b', 'PB', 'Other', 1, 'user:owner')")
                .update();
        record("task", "PA:STAYED", "a");
        record("task", "PA:MOVED", "b");
        record("issue", "PA-I-0001", "a");
        record("issue", "PA-I-0002", "b");
        for (String owner : List.of("PA:STAYED", "PA:MOVED")) {
            selector("TASK", owner, 1, "INCLUDE", "TAG", "SLOW");
            member("TASK", owner);
        }
        for (String owner : List.of("PA-I-0001", "PA-I-0002")) {
            selector("ISSUE", owner, 1, "INCLUDE", "KIND", "E2E");
            member("ISSUE", owner);
        }
        jdbc.sql("UPDATE spec SET project_id = 'b' WHERE id = 'PA-S-0002'").update();
        specLink("PA-S-0001", "PA-TC-INT-0001", 0);
        specLink("PA-S-0002", "PA-TC-INT-0001", 0);

        assertThat(migrator.migrate()).containsExactly(80);

        assertThat(texts("SELECT owner_id FROM test_link ORDER BY owner_id"))
                .containsExactly("PA-I-0001", "PA-S-0001", "PA:STAYED");
        assertThat(texts("SELECT owner_id FROM test_scope_member ORDER BY owner_id")).containsExactly("PA-I-0001", "PA:STAYED");
    }

    private void member(String entity, String owner) {
        jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES (:entity, :owner, 'PA-TC-UNIT-0001', 'a', 'a|1.0')").param("entity", entity).param("owner", owner).update();
    }

    private void alias(String old, String later) {
        jdbc.sql("UPDATE test_case SET state = 'RETIRED' WHERE id = :id").param("id", old).update();
        jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                + "VALUES ('a', :old, :new, 'user:owner', :at)").param("old", old).param("new", later)
                .param("at", UtcTime.toDb(T0)).update();
    }

    private void drop(String entity, String owner, String milestone, String caseId) {
        jdbc.sql("INSERT INTO test_scope_drop (owner_entity, owner_id, milestone_id, case_id, project_id, history_id) "
                + "VALUES (:entity, :owner, :milestone, :case, 'a', 1)").param("entity", entity).param("owner", owner)
                .param("milestone", milestone).param("case", caseId).update();
    }

    private void demand(String owner, String caseId) {
        jdbc.sql("INSERT INTO test_case_demand (owner_entity, owner_id, case_id, project_id, history_id) "
                + "VALUES ('TASK', :owner, :case, 'a', 1)").param("owner", owner).param("case", caseId).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-0443")
    @Test
    @DisplayName("the drops and the requests of a case that was renumbered, also twice, move to its latest number; a milestone that "
            + "still links the old number keeps its drop, and a drop or a request that the new number has already, or a case that "
            + "is back, goes")
    void dropsAndRequestsFollowRenumberedCases() {
        project();
        caseOf("E2E", 1, 4);
        jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES ('a|0.9', 'a', '0.9', 0, 'CLOSED')")
                .update();
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, reason, "
                + "operation_key) VALUES (1, CURRENT_TIMESTAMP, 'claude:a', 'ledger_author', 'DECLARED', 'TASK', 'PA-T-0001', "
                + "'CREATE', '{}', 'a reason that is long', 'op-1')").update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES ('a', 'PA-TC-UNIT-0001', 'a|0.9', 0, 0, 'claude:a', :at)").param("at", UtcTime.toDb(T0))
                .update();
        alias("PA-TC-UNIT-0001", "PA-TC-INT-0001");
        alias("PA-TC-INT-0001", "PA-TC-E2E-0001");
        drop("TASK", "PA-T-0001", "a|1.0", "PA-TC-UNIT-0001");
        drop("TASK", "PA-T-0001", "a|0.9", "PA-TC-UNIT-0001");
        drop("TASK", "PA-T-0002", "a|1.0", "PA-TC-UNIT-0001");
        drop("TASK", "PA-T-0002", "a|1.0", "PA-TC-E2E-0001");
        drop("TASK", "PA-T-0003", "a|1.0", "PA-TC-INT-0001");
        // the upgrade keeps a member only when its record is of the project of the row
        record("task", "PA-T-0003", "a");
        jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES ('TASK', 'PA-T-0003', 'PA-TC-E2E-0001', 'a', 'a|1.0')").update();
        drop("MILESTONE", "a|1.0", "a|1.0", "PA-TC-UNIT-0001");
        demand("PA-T-0001", "PA-TC-UNIT-0001");
        demand("PA-T-0001", "PA-TC-UNIT-0002");
        demand("PA-T-0002", "PA-TC-UNIT-0001");
        demand("PA-T-0002", "PA-TC-E2E-0001");

        assertThat(migrator.migrate()).containsExactly(80);

        assertThat(texts("SELECT owner_id || ' ' || milestone_id || ' ' || case_id FROM test_scope_drop "
                + "ORDER BY owner_id, milestone_id, case_id")).containsExactlyInAnyOrder(
                        "PA-T-0001 a|0.9 PA-TC-UNIT-0001",
                        "PA-T-0001 a|1.0 PA-TC-E2E-0001",
                        "PA-T-0002 a|1.0 PA-TC-E2E-0001",
                        "a|1.0 a|1.0 PA-TC-E2E-0001");
        assertThat(texts("SELECT owner_id || ' ' || case_id FROM test_case_demand ORDER BY owner_id, case_id")).containsExactly(
                "PA-T-0001 PA-TC-E2E-0001", "PA-T-0001 PA-TC-UNIT-0002", "PA-T-0002 PA-TC-E2E-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-0441")
    @Test
    @DisplayName("the selectors of the test scopes become links with their numbers, the links of cases to a specification become "
            + "its links in the order they were made, the members stay, the old tables go and the purposes and the coverage gate "
            + "are there")
    void bothWaysBecomeLinksOfOneTable() {
        project();
        record("task", "PA-T-0001", "a");
        record("issue", "PA-I-0001", "a");
        selector("TASK", "PA-T-0001", 2, "INCLUDE", "CASE", "PA-TC-UNIT-0001");
        selector("TASK", "PA-T-0001", 5, "EXCLUDE", "TAG", "SLOW");
        selector("ISSUE", "PA-I-0001", 1, "INCLUDE", "KIND", "E2E");
        jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES ('TASK', 'PA-T-0001', 'PA-TC-UNIT-0001', 'a', 'a|1.0')").update();
        specLink("PA-S-0001", "PA-TC-UNIT-0002", 1);
        specLink("PA-S-0001", "PA-TC-UNIT-0001", 1);
        specLink("PA-S-0001", "PA-TC-INT-0001", 0);
        specLink("PA-S-0002", "PA-TC-INT-0001", 0);

        assertThat(migrator.migrate()).containsExactly(80);

        assertThat(texts("SELECT owner_entity || ' ' || owner_id || ' ' || link_no || ' ' || link_mode || ' ' || pattern_kind "
                + "|| ' ' || pattern || ' ' || COALESCE(milestone_id, '-') || ' ' || linked_by FROM test_link "
                + "ORDER BY owner_entity, owner_id, link_no")).containsExactly(
                        "ISSUE PA-I-0001 1 INCLUDE KIND E2E a|1.0 claude:a",
                        "SPEC PA-S-0001 1 INCLUDE CASE PA-TC-INT-0001 - claude:b",
                        "SPEC PA-S-0001 2 INCLUDE CASE PA-TC-UNIT-0001 - claude:b",
                        "SPEC PA-S-0001 3 INCLUDE CASE PA-TC-UNIT-0002 - claude:b",
                        "SPEC PA-S-0002 1 INCLUDE CASE PA-TC-INT-0001 - claude:b",
                        "TASK PA-T-0001 2 INCLUDE CASE PA-TC-UNIT-0001 a|1.0 claude:a",
                        "TASK PA-T-0001 5 EXCLUDE TAG SLOW a|1.0 claude:a");
        assertThat(texts("SELECT COUNT(*) FROM test_link WHERE item_key IS NOT NULL OR carried_from IS NOT NULL "
                + "OR rule_ver_no IS NOT NULL")).containsExactly("0");
        assertThat(texts("SELECT owner_id || ' ' || case_id FROM test_scope_member")).containsExactly("PA-T-0001 PA-TC-UNIT-0001");
        assertThat(texts("SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema() "
                + "AND table_name IN ('test_selector', 'test_case_spec', 'test_link', 'test_item_drop', 'test_item_demand', "
                + "'purpose') ORDER BY table_name"))
                .containsExactly("purpose", "test_item_demand", "test_item_drop", "test_link");
        assertThat(texts("SELECT default_val FROM project_attr_def WHERE attr_name = 'coverage_gate'")).containsExactly("N");
        assertThat(texts("SELECT CAST(next_purpose_no AS VARCHAR(20)) FROM project")).containsExactly("0");
    }

    /** An attribute that the owner added, of a name that the files after V71 add themselves. */
    private static void ownerAttribute(JdbcClient jdbc, String name) {
        jdbc.sql("INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, multi_use, main_use, required_flag, "
                + "system_flag, max_count, sort_order, state, version, created_by) VALUES (:name, 'mine', 'mine', 'TEXT', 0, 0, "
                + "0, 0, 1, 90, 'ACTIVE', 0, 'user:owner')").param("name", name).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-NEW-h3-4")
    @Test
    @DisplayName("a ledger of 18.1.x that holds attributes of the names that V78 and V80 add is refused before its first file, "
            + "naming them")
    void attributesOfTheAddedNamesRefuseTheUpgradeBeforeItsFirstFile(Databases databases) {
        DataSource owner = Databases.tablesOf(databases.newDatabaseAt(71));
        JdbcClient before = TestSql.client(owner);
        String schema = before.sql("SELECT current_schema()").query(String.class).single();
        ownerAttribute(before, "coverage_gate");
        ownerAttribute(before, "coverage_line_min");
        SchemaMigrator upgrade = SchemaFiles.migrator(owner, schema,
                SchemaFiles.shippedUpTo(temp.resolve("all"), 80).toUri().toString(), T0);

        assertThatThrownBy(upgrade::migrate).isInstanceOfSatisfying(InfrastructureException.class, refused -> {
            assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_ATTRIBUTE_NAME_TAKEN);
            assertThat(refused.args()).containsExactly("coverage_gate, coverage_line_min");
        });
        assertThat(before.sql("SELECT MAX(version) FROM schema_history").query(Integer.class).single()).isEqualTo(71);
    }
}
