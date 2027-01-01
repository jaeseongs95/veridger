// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;
import org.veridger.testplatform.database.StoredRows;

/** REPO-001, REPO-002, REPO-005, SCH-012, SCH-016 to SCH-018 and the catalog half of ANSI-004 / ANSI-014. */
@VeridgerKind("INT")
@DatabaseTest
class SchemaCatalogTest {

    private static final java.util.regex.Pattern TIME_DEFAULT =
            java.util.regex.Pattern.compile("CURRENT_|LOCALTIME|NOW|SYSDATE");

    static final Set<String> TABLES = Set.of("project", "default_project", "task", "spec", "issue", "deliverable", "issue_case",
            "issue_task", "issue_spec", "spec_task", "issue_relation",
            "adr", "adr_link", "ledger_session", "session_grant", "grant_preset", "grant_preset_scope", "session_key", "session_token",
            "host_key", "owner_audit", "history", "history_milestone", "request_receipt", "common_code",
            "code_revision", "id_counter", "schema_history", "driver_audit_key", "owner_passkey_user",
            "owner_passkey", "owner_passkey_counter", "owner_passkey_revocation", "owner_passkey_code",
            "upload_staging", "upload_quota_gate", "attachment", "attachment_file", "attachment_storage", "attachment_location",
            "milestone", "milestone_item",
            "admin_session_policy", "admin_session_family", "admin_session_token",
            "oauth_signing_key", "oauth_client", "oauth_auth_code", "oauth_token_family", "oauth_refresh_token", "oauth_token_policy",
            "oauth_setting", "oauth_key_request", "oauth_pending_consent",
            "verification", "verification_target", "verification_item", "verification_evidence", "verification_retraction",
            "verification_waiver", "project_attr_def", "project_attr",
            "test_case_seq", "test_case", "test_case_milestone", "test_case_alias", "test_case_test", "test_tag", "test_case_tag", "test_link", "test_item_drop", "test_item_demand", "purpose", "test_scope_member", "test_scope_drop", "test_case_demand", "test_run", "test_run_coverage", "test_run_shard", "test_result", "test_result_part", "test_case_state", "test_ms_summary", "test_ingest", "test_ingest_file", "test_job", "test_completion_waiver", "test_waiver_milestone",
            "test_ci_token", "test_oidc_trust", "test_oidc_jti", "test_ci_exchange",
            "work_rule_lock", "code_namespace", "work_rule_set", "work_rule_set_project", "work_rule",
            "work_rule_ver", "work_rule_ver_phase", "work_rule_rev", "work_rule_rev_item",
            "project_rules_head", "project_rules_rev", "project_rules_rev_set", "work_rule_proposal",
            "work_rule_draft", "work_rule_ack", "work_rule_waiver", "issue_rule_link", "review_guidelines");

    /** The timestamp columns of the schema, exactly as the catalogue lists them (SCH-018). */
    static final Set<String> TIMESTAMP_COLUMNS = Set.of("issue.created_at", "issue.updated_at", "spec.created_at",
            "adr.decided_at", "adr.created_at", "adr.updated_at",
            "spec.updated_at", "task.created_at", "task.updated_at", "deliverable.checked_at",
            "deliverable.recorded_at", "issue_case.observed_at", "issue_case.recorded_at",
            "ledger_session.opened_at", "session_grant.granted_at", "session_grant.expires_at", "session_grant.revoked_at",
            "session_grant.last_used_at", "grant_preset.created_at", "grant_preset.updated_at", "session_key.registered_at", "session_key.revoked_at",
            "session_token.issued_at", "session_token.expires_at", "session_token.revoked_at",
            "session_token.last_used_at", "host_key.registered_at", "host_key.revoked_at", "owner_audit.occurred_at", "history.occurred_at",
            "history_milestone.occurred_at",
            "request_receipt.created_at", "schema_history.applied_at", "owner_passkey.registered_at",
            "project_attr_def.created_at", "project_attr.created_at",
            "owner_passkey_counter.updated_at", "owner_passkey_revocation.revoked_at", "owner_passkey_code.issued_at",
            "owner_passkey_code.expires_at", "owner_passkey_code.used_at", "upload_staging.expires_at",
            "upload_staging.created_at", "upload_staging.updated_at", "attachment.created_at",
            "attachment_storage.created_at",
            "admin_session_policy.updated_at", "admin_session_family.created_at",
            "admin_session_family.last_seen_at", "admin_session_family.expires_at",
            "admin_session_family.revoked_at", "admin_session_token.issued_at",
            "admin_session_token.rotated_at",
            "oauth_signing_key.created_at", "oauth_signing_key.retired_at",
            "oauth_client.created_at", "oauth_client.revoked_at",
            "oauth_auth_code.issued_at", "oauth_auth_code.handoff_expires_at", "oauth_auth_code.handed_off_at",
            "oauth_auth_code.expires_at", "oauth_auth_code.consumed_at",
            "oauth_token_family.created_at", "oauth_token_family.refreshed_at", "oauth_token_family.expires_at",
            "oauth_token_family.revoked_at", "oauth_refresh_token.issued_at", "oauth_refresh_token.rotated_at", "oauth_token_policy.updated_at",
            "oauth_setting.updated_at", "oauth_key_request.requested_at", "oauth_key_request.fulfilled_at",
            "oauth_pending_consent.created_at", "oauth_pending_consent.expires_at", "oauth_pending_consent.consumed_at",
            "verification.performed_at", "verification.recorded_at", "verification_retraction.retracted_at",
            "verification_waiver.waived_at",
            "test_case_test.synced_at", "test_link.linked_at", "purpose.proposed_at", "purpose.confirmed_at", "test_tag.created_at",
            "test_case.created_at", "test_case.updated_at", "test_case_milestone.linked_at", "test_case_alias.recorded_at", "test_run.created_at", "test_run.published_at", "test_run_shard.created_at", "test_case_state.result_at", "test_case_state.non_ci_result_at", "test_ingest.created_at", "test_ingest.purge_after", "test_ingest_file.created_at", "test_job.accepted_at", "test_job.started_at", "test_job.changed_at", "test_completion_waiver.waived_at",
            "test_ci_token.created_at", "test_ci_token.expires_at", "test_ci_token.last_used_at", "test_ci_token.revoked_at",
            "test_oidc_trust.created_at", "test_oidc_trust.updated_at",
            "test_oidc_jti.expires_at", "test_oidc_jti.created_at",
            "test_ci_exchange.created_at", "test_ci_exchange.expires_at", "test_ci_exchange.revoked_at",
            "work_rule_ver.created_at", "work_rule_rev.published_at", "project_rules_rev.created_at",
            "work_rule_proposal.proposed_at", "work_rule_proposal.decided_at", "work_rule_ack.acked_at",
            "work_rule_waiver.waived_at", "review_guidelines.saved_at");

    private LedgerTestContext ctx;
    private JdbcClient jdbc;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        jdbc = TestSql.client(ctx.pool());
    }

    private <T> T withConnection(ConnectionWork<T> work) {
        // Spring gets and releases the connection and turns a SQLException into a DataAccessException
        return TestSql.template(ctx.pool()).execute(work::run);
    }

    interface ConnectionWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private Set<String> tableNames(String type) {
        return withConnection(c -> {
            Set<String> names = new TreeSet<>();
            try (ResultSet rs = c.getMetaData().getTables(c.getCatalog(), c.getSchema(), null, new String[] {type})) {
                while (rs.next()) {
                    names.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
                }
            }
            return names;
        });
    }

    private record Column(String table, String name, int type, boolean nullable, @Nullable String defaultValue) {
        String key() {
            return table + "." + name;
        }
    }

    private List<Column> columns() {
        return withConnection(c -> {
            List<Column> columns = new ArrayList<>();
            try (ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), c.getSchema(), null, null)) {
                while (rs.next()) {
                    columns.add(new Column(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT),
                            rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT), rs.getInt("DATA_TYPE"),
                            "YES".equals(rs.getString("IS_NULLABLE")), rs.getString("COLUMN_DEF")));
                }
            }
            return columns;
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0472")
    @DisplayName("REPO-001: the tables are exactly the designed ones")
    @Test
    void repo001_theTablesAreExactlyTheDesignedOnes() {
        assertThat(tableNames("TABLE")).isEqualTo(new TreeSet<>(TABLES));
        assertThat(tableNames("VIEW")).as("no views").isEmpty();
        assertThat(columns().stream().filter(c -> "issue".equals(c.table())).map(Column::name)).contains("case_seq");
        assertThat(columns().stream().filter(c -> "history".equals(c.table())).map(Column::name))
                .contains("source_ref", "owner_key", "project_id");
    }

    /**
     * The file has one line for each primary, unique and foreign key: a migration that adds, changes or drops one changes the file
     * too, so no key goes by accident. That PostgreSQL refuses a row that breaks a key needs no test.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10140")
    @DisplayName("the primary, unique and foreign keys of the tables are exactly the designed ones")
    @Test
    void theKeysAreExactlyTheDesignedOnes() throws IOException {
        List<String> designed = new ClassPathResource("schema-keys.txt", SchemaCatalogTest.class)
                .getContentAsString(StandardCharsets.UTF_8).lines().toList();

        assertThat(jdbc.sql("""
                SELECT t.relname || ' ' || c.conname || ' ' || pg_get_constraintdef(c.oid)
                FROM pg_constraint c JOIN pg_class t ON t.oid = c.conrelid
                WHERE c.contype IN ('p', 'u', 'f') AND t.relnamespace = CAST(current_schema() AS regnamespace)
                UNION ALL
                SELECT t.relname || ' ' || x.relname || ' UNIQUE INDEX ' || substring(pg_get_indexdef(i.indexrelid) FROM '\\(.*')
                FROM pg_index i JOIN pg_class t ON t.oid = i.indrelid JOIN pg_class x ON x.oid = i.indexrelid
                WHERE i.indisunique AND t.relnamespace = CAST(current_schema() AS regnamespace)
                AND NOT EXISTS (SELECT 1 FROM pg_constraint c WHERE c.conindid = i.indexrelid AND c.contype IN ('p', 'u'))
                """).query(String.class).list()).containsExactlyInAnyOrderElementsOf(designed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10500")
    @DisplayName("every table that names a milestone of a project names it by the project and the id")
    @Test
    void everyMilestoneOfAProjectIsReferredToWithItsProject() {
        Map<String, List<Column>> byTable = columns().stream().collect(Collectors.groupingBy(Column::table));
        Set<String> naming = byTable.entrySet().stream()
                .filter(e -> e.getValue().stream().map(Column::name).toList().containsAll(List.of("project_id", "milestone_id")))
                .map(Map.Entry::getKey).collect(Collectors.toSet());

        assertThat(jdbc.sql("SELECT t.relname FROM pg_constraint c JOIN pg_class t ON t.oid = c.conrelid "
                + "WHERE c.contype = 'f' AND t.relnamespace = CAST(current_schema() AS regnamespace) "
                + "AND pg_get_constraintdef(c.oid) = 'FOREIGN KEY (project_id, milestone_id) REFERENCES "
                        + "milestone(project_id, id)'")
                .query(String.class).set()).containsExactlyInAnyOrderElementsOf(naming);
    }

    @RequiredArgsConstructor
    private enum SchemaObjectView {
        TRIGGERS("SELECT COUNT(*) FROM information_schema.triggers WHERE event_object_schema = :schema"),
        ROUTINES("SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = :schema"),
        SEQUENCES("SELECT COUNT(*) FROM information_schema.sequences WHERE sequence_schema = :schema");

        private final String countSql;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0464")
    @DisplayName("ATA-015: where a stored file is and the key that encrypts it are columns of attachment_storage and of no other table of an attachment")
    @Test
    void ata015_theLocationAndTheKeyLiveInAttachmentStorage() {
        assertThat(columns()).filteredOn(c -> Set.of("storage_key", "key_id").contains(c.name())
                && c.table().startsWith("attachment")).extracting(Column::key)
                .containsExactlyInAnyOrder("attachment_storage.storage_key", "attachment_storage.key_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9555")
    @DisplayName("ANSI-004: the schema owns no triggers routines or sequences")
    @ParameterizedTest
    @EnumSource(SchemaObjectView.class)
    void ansi004_theSchemaOwnsNoTriggersRoutinesOrSequences(SchemaObjectView view) {
        String schema = withConnection(Connection::getSchema);
        assertThat(jdbc.sql(view.countSql).param("schema", schema).query(Integer.class).single()).isZero();
    }

    /** The application checks the values that it writes: the constraints of the records and of the parameters of the repositories. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9556")
    @DisplayName("the schema has no CHECK")
    @Test
    void theSchemaHasNoCheck() {
        assertThat(jdbc.sql("SELECT c.conname FROM pg_constraint c WHERE c.contype = 'c' "
                + "AND c.connamespace = (SELECT oid FROM pg_namespace WHERE nspname = current_schema())")
                .query(String.class).list()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0478")
    @DisplayName("REPO-005: created by is not null")
    @ParameterizedTest
    @ValueSource(strings = {"project", "task", "spec", "issue", "issue_task", "issue_spec",
            "spec_task", "issue_relation", "common_code"})
    void repo005_createdByIsNotNull(String table) {
        assertThat(columns()).filteredOn(c -> Objects.equals(c.table(), table) && "created_by".equals(c.name()))
                .singleElement().satisfies(c -> assertThat(c.nullable()).isFalse());
    }

    /** RUN-010 (SCH-012): the history table in the common form of the three products (format 2). */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0481")
    @DisplayName("SCH-012 / RUN-010: schema history has exactly the columns of the common form")
    @Test
    void sch012_run010_schemaHistoryHasExactlyTheColumnsOfTheCommonForm() {
        assertThat(columns().stream().filter(c -> "schema_history".equals(c.table())).map(Column::name))
                .containsExactlyInAnyOrder("version", "attempt", "script", "digest", "applied_at", "outcome");
        record Shape(String name, String type, @Nullable Integer length, String nullable) {
        }
        assertThat(jdbc.sql("SELECT column_name, data_type, character_maximum_length, is_nullable FROM "
                + "information_schema.columns WHERE table_schema = CURRENT_SCHEMA AND table_name = 'schema_history' "
                + "ORDER BY column_name").query((rs, _) -> new Shape(rs.getString(1), rs.getString(2),
                        (Integer) rs.getObject(3), rs.getString(4))).list()).containsExactly(
                new Shape("applied_at", "timestamp without time zone", null, "NO"),
                new Shape("attempt", "integer", null, "NO"), new Shape("digest", "character", 64, "NO"),
                new Shape("outcome", "character varying", 10, "NO"), new Shape("script", "character varying", 255, "NO"),
                new Shape("version", "bigint", null, "NO"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM schema_history WHERE outcome = 'SUCCEEDED'").query(Integer.class)
                .single()).isGreaterThanOrEqualTo(3);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM schema_history WHERE outcome <> 'SUCCEEDED'").query(Integer.class)
                .single()).as("a migrated schema has no failed attempt").isZero();
    }

    /**
     * OPK-013: the idempotency key column is operation_key VARCHAR(128) NOT NULL in history and request_receipt
     * (the table name stays); the column request_id is gone.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0469")
    @ParameterizedTest
    @ValueSource(strings = {"history", "request_receipt"})
    void opk013_operationKeyIsAVarchar128NotNullAndRequestIdIsGone(String table) {
        assertThat(jdbc.sql("SELECT data_type, character_maximum_length, is_nullable FROM information_schema.columns "
                + "WHERE table_schema = CURRENT_SCHEMA AND table_name = :table AND column_name = 'operation_key'")
                .param("table", table).query((rs, _) -> rs.getString(1) + "/" + rs.getInt(2) + "/"
                        + rs.getString(3)).list()).containsExactly("character varying/128/NO");
        assertThat(columns().stream().filter(c -> table.equals(c.table())).map(Column::name))
                .contains("operation_key").doesNotContain("request_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0475")
    @DisplayName("SCH-016: seed codes")
    @Test
    void sch016_seedCodes() {
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'ISSUE_SEVERITY' AND state = 'ACTIVE' "
                + "ORDER BY sort_order").query(String.class).list()).containsExactly("P1", "P2", "P3");
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'ISSUE_SEVERITY' AND state = "
                + "'INACTIVE'").query(String.class).list()).containsExactly("UNRATED");
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'RELATION_KIND' AND state = 'ACTIVE' "
                + "ORDER BY sort_order").query(String.class).list()).containsExactly("same_site", "caused_by",
                "blocks", "same_family", "same_work_unit", "regression_of");
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'DELIVERABLE_KIND' AND state = 'ACTIVE' "
                + "ORDER BY sort_order").query(String.class).list()).containsExactly("code_change", "document",
                "media", "design", "dataset", "specification", "artifact", "other");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group = 'ISSUE_CATEGORY'")
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT DISTINCT code_group FROM common_code").query(String.class).list())
                .containsExactlyInAnyOrder("ISSUE_SEVERITY", "DELIVERABLE_KIND", "RELATION_KIND", "PROJECT_KIND",
                        "WORK_RULE_KIND", "RULES_ENFORCEMENT", "TEST_CASE_KIND");
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'PROJECT_KIND' AND atrb01 = 'Y'")
                .query(String.class).list()).containsExactly("software");
    }

    /** SCH-035: V4 adds the direction to every code; only caused_by and blocks of the seed are GIVEN. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0465")
    @DisplayName("SCH-035: the direction of the relation kinds")
    @Test
    void sch035_theDirectionOfTheRelationKinds() {
        assertThat(columns()).filteredOn(c -> Objects.equals(c.table(), "common_code") && "direction".equals(c.name()))
                .singleElement().satisfies(c -> {
                    assertThat(c.type()).isEqualTo(Types.VARCHAR);
                    assertThat(c.nullable()).isFalse();
                });
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE direction = 'GIVEN' ORDER BY code")
                .query(String.class).list()).containsExactly("blocks", "caused_by");
        assertThat(jdbc.sql("SELECT code FROM common_code WHERE code_group = 'RELATION_KIND' AND direction = "
                + "'CANONICAL' ORDER BY sort_order").query(String.class).list())
                .containsExactly("same_site", "same_family", "same_work_unit", "regression_of");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group <> 'RELATION_KIND' AND direction <> "
                + "'CANONICAL'").query(Integer.class).single()).isZero();
    }

    /** SCH-036 (TX-04): V5 adds the version of a common code; every code that exists starts at 0. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0479")
    @DisplayName("SCH-036: the version of the common codes")
    @Test
    void sch036_theVersionOfTheCommonCodes() {
        assertThat(columns()).filteredOn(c -> Objects.equals(c.table(), "common_code") && "version".equals(c.name()))
                .singleElement().satisfies(c -> {
                    assertThat(c.type()).isEqualTo(Types.BIGINT);
                    assertThat(c.nullable()).isFalse();
                });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group = 'ISSUE_SEVERITY' AND code = 'P1' "
                + "AND version = 0").query(Integer.class).single())
                .as("the seed codes start at version 0").isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0473")
    @DisplayName("SCH-017: counters and revision row")
    @Test
    void sch017_countersAndRevisionRow() {
        assertThat(jdbc.sql("SELECT name FROM id_counter ORDER BY name").query(String.class).list())
                .containsExactly("DELIVERABLE", "HISTORY", "HOST_KEY", "ISSUE_CASE", "OAUTH_AUTH_CODE",
                        "OAUTH_SIGNING_KEY", "OWNER_AUDIT", "SESSION_GRANT", "SESSION_KEY", "SESSION_TOKEN");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM code_revision").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM upload_quota_gate").query(Integer.class).single()).isEqualTo(1);
        Project fresh = new Seed(ctx).project();
        assertThat(jdbc.sql("SELECT next_issue_no + next_spec_no + next_task_no FROM project WHERE id = :id")
                .param("id", fresh.id().value()).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0466")
    @DisplayName("SCH-018: timestamp columns are exactly the listed ones without defaults")
    @Test
    void sch018_timestampColumnsAreExactlyTheListedOnesWithoutDefaults() {
        List<Column> timestamps = columns().stream().filter(c -> c.type() == Types.TIMESTAMP).toList();
        assertThat(timestamps.stream().map(Column::key)).containsExactlyInAnyOrderElementsOf(TIMESTAMP_COLUMNS);
        assertThat(timestamps).allSatisfy(c -> assertThat(c.defaultValue()).as(c.key()).isNull());
        assertThat(columns()).noneMatch(c -> c.type() == Types.TIMESTAMP_WITH_TIMEZONE
                || c.type() == Types.TIME_WITH_TIMEZONE);
        // ANSI-014 (catalog): no column of any type has a time default
        assertThat(columns()).noneMatch(c -> c.defaultValue() != null
                && TIME_DEFAULT.matcher(c.defaultValue().toUpperCase(Locale.ROOT)).find());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10468")
    @Test
    @DisplayName("a link of a test case takes a milestone of its own project and is refused one of another project")
    void aTestLinkTakesAMilestoneOfItsOwnProject() {
        Seed seed = new Seed(ctx);
        String own = seed.project().id().value();
        String other = seed.project().id().value();
        ctx.txVoid(() -> List.of(own, other).forEach(project -> ctx.bean(MilestoneRepository.class)
                .insert(project, project + "|M", "Spring", "first")));
        String insert = "INSERT INTO test_link (project_id, owner_entity, owner_id, link_no, milestone_id, link_mode, pattern_kind, "
                + "pattern, linked_by, linked_at) VALUES (:project, 'ISSUE', 'X-I-0001', :no, :milestone, 'INCLUDE', 'KIND', 'UNIT', "
                + "'user:owner', CAST('2026-12-28 09:00:00' AS TIMESTAMP))";

        assertThat(jdbc.sql(insert).param("project", own).param("no", 1).param("milestone", own + "|M").update()).isOne();
        assertThatThrownBy(() -> jdbc.sql(insert).param("project", own).param("no", 2).param("milestone", other + "|M").update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_tlink_milestone");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0460")
    @ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("admin session policy defaults to 1440 minutes (1 day)")
    void theAdminSessionPolicyDefaultsToOneDay() {
        assertThat(jdbc.sql("SELECT ttl_minutes FROM admin_session_policy WHERE id = 1").query(Integer.class).single())
                .isEqualTo(1440);
    }
}
