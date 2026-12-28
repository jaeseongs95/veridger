// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The statement that reads no row of each table the grant template gives the application account, one fixed text per table:
 * the start check runs these statements as they are written here, one alone or several joined with {@code UNION ALL}, and
 * never puts a table name into a statement. The tables are
 * those of {@code db-templates/dml-grants.sql}; a test compares the two, so a table the template grants without a statement
 * here, or a statement here for a table the template does not grant, fails the build.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TableReadProbes {

    @RequiredArgsConstructor
    private enum Probe {
        PROJECT("project", "SELECT COUNT(*) FROM project WHERE 1 = 0"),
        DEFAULT_PROJECT("default_project", "SELECT COUNT(*) FROM default_project WHERE 1 = 0"),
        MILESTONE("milestone", "SELECT COUNT(*) FROM milestone WHERE 1 = 0"),
        MILESTONE_ITEM("milestone_item", "SELECT COUNT(*) FROM milestone_item WHERE 1 = 0"),
        COMMON_CODE("common_code", "SELECT COUNT(*) FROM common_code WHERE 1 = 0"),
        CODE_REVISION("code_revision", "SELECT COUNT(*) FROM code_revision WHERE 1 = 0"),
        PROJECT_ATTR_DEF("project_attr_def", "SELECT COUNT(*) FROM project_attr_def WHERE 1 = 0"),
        PROJECT_ATTR("project_attr", "SELECT COUNT(*) FROM project_attr WHERE 1 = 0"),
        TEST_CASE_SEQ("test_case_seq", "SELECT COUNT(*) FROM test_case_seq WHERE 1 = 0"),
        TEST_CASE("test_case", "SELECT COUNT(*) FROM test_case WHERE 1 = 0"),
        TEST_CASE_MILESTONE("test_case_milestone", "SELECT COUNT(*) FROM test_case_milestone WHERE 1 = 0"),
        TEST_CASE_ALIAS("test_case_alias", "SELECT COUNT(*) FROM test_case_alias WHERE 1 = 0"),
        TEST_CASE_TEST("test_case_test", "SELECT COUNT(*) FROM test_case_test WHERE 1 = 0"),
        TEST_TAG("test_tag", "SELECT COUNT(*) FROM test_tag WHERE 1 = 0"),
        TEST_CASE_TAG("test_case_tag", "SELECT COUNT(*) FROM test_case_tag WHERE 1 = 0"),
        TEST_LINK("test_link", "SELECT COUNT(*) FROM test_link WHERE 1 = 0"),
        TEST_ITEM_DROP("test_item_drop", "SELECT COUNT(*) FROM test_item_drop WHERE 1 = 0"),
        TEST_ITEM_DEMAND("test_item_demand", "SELECT COUNT(*) FROM test_item_demand WHERE 1 = 0"),
        PURPOSE("purpose", "SELECT COUNT(*) FROM purpose WHERE 1 = 0"),
        TEST_SCOPE_MEMBER("test_scope_member", "SELECT COUNT(*) FROM test_scope_member WHERE 1 = 0"),
        TEST_SCOPE_DROP("test_scope_drop", "SELECT COUNT(*) FROM test_scope_drop WHERE 1 = 0"),
        TEST_CASE_DEMAND("test_case_demand", "SELECT COUNT(*) FROM test_case_demand WHERE 1 = 0"),
        TEST_RUN("test_run", "SELECT COUNT(*) FROM test_run WHERE 1 = 0"),
        TEST_RUN_COVERAGE("test_run_coverage", "SELECT COUNT(*) FROM test_run_coverage WHERE 1 = 0"),
        TEST_RUN_SHARD("test_run_shard", "SELECT COUNT(*) FROM test_run_shard WHERE 1 = 0"),
        TEST_RESULT("test_result", "SELECT COUNT(*) FROM test_result WHERE 1 = 0"),
        TEST_RESULT_PART("test_result_part", "SELECT COUNT(*) FROM test_result_part WHERE 1 = 0"),
        TEST_CASE_STATE("test_case_state", "SELECT COUNT(*) FROM test_case_state WHERE 1 = 0"),
        TEST_MS_SUMMARY("test_ms_summary", "SELECT COUNT(*) FROM test_ms_summary WHERE 1 = 0"),
        TEST_COMPLETION_WAIVER("test_completion_waiver", "SELECT COUNT(*) FROM test_completion_waiver WHERE 1 = 0"),
        TEST_COMPLETION_WAIVER_MILESTONE("test_completion_waiver_milestone",
                "SELECT COUNT(*) FROM test_completion_waiver_milestone WHERE 1 = 0"),
        TEST_INGEST("test_ingest", "SELECT COUNT(*) FROM test_ingest WHERE 1 = 0"),
        TEST_JOB("test_job", "SELECT COUNT(*) FROM test_job WHERE 1 = 0"),
        TEST_INGEST_FILE("test_ingest_file", "SELECT COUNT(*) FROM test_ingest_file WHERE 1 = 0"),
        ID_COUNTER("id_counter", "SELECT COUNT(*) FROM id_counter WHERE 1 = 0"),
        TASK("task", "SELECT COUNT(*) FROM task WHERE 1 = 0"),
        SPEC("spec", "SELECT COUNT(*) FROM spec WHERE 1 = 0"),
        ISSUE("issue", "SELECT COUNT(*) FROM issue WHERE 1 = 0"),
        DELIVERABLE("deliverable", "SELECT COUNT(*) FROM deliverable WHERE 1 = 0"),
        ISSUE_CASE("issue_case", "SELECT COUNT(*) FROM issue_case WHERE 1 = 0"),
        ISSUE_TASK("issue_task", "SELECT COUNT(*) FROM issue_task WHERE 1 = 0"),
        ISSUE_SPEC("issue_spec", "SELECT COUNT(*) FROM issue_spec WHERE 1 = 0"),
        SPEC_TASK("spec_task", "SELECT COUNT(*) FROM spec_task WHERE 1 = 0"),
        ISSUE_RELATION("issue_relation", "SELECT COUNT(*) FROM issue_relation WHERE 1 = 0"),
        ADR("adr", "SELECT COUNT(*) FROM adr WHERE 1 = 0"),
        REVIEW_GUIDELINES("review_guidelines", "SELECT COUNT(*) FROM review_guidelines WHERE 1 = 0"),
        ADR_LINK("adr_link", "SELECT COUNT(*) FROM adr_link WHERE 1 = 0"),
        VERIFICATION("verification", "SELECT COUNT(*) FROM verification WHERE 1 = 0"),
        VERIFICATION_TARGET("verification_target", "SELECT COUNT(*) FROM verification_target WHERE 1 = 0"),
        VERIFICATION_ITEM("verification_item", "SELECT COUNT(*) FROM verification_item WHERE 1 = 0"),
        VERIFICATION_EVIDENCE("verification_evidence", "SELECT COUNT(*) FROM verification_evidence WHERE 1 = 0"),
        VERIFICATION_RETRACTION("verification_retraction", "SELECT COUNT(*) FROM verification_retraction WHERE 1 = 0"),
        VERIFICATION_WAIVER("verification_waiver", "SELECT COUNT(*) FROM verification_waiver WHERE 1 = 0"),
        SESSION_GRANT("session_grant", "SELECT COUNT(*) FROM session_grant WHERE 1 = 0"),
        GRANT_PRESET("grant_preset", "SELECT COUNT(*) FROM grant_preset WHERE 1 = 0"),
        GRANT_PRESET_SCOPE("grant_preset_scope", "SELECT COUNT(*) FROM grant_preset_scope WHERE 1 = 0"),
        LEDGER_SESSION("ledger_session", "SELECT COUNT(*) FROM ledger_session WHERE 1 = 0"),
        SESSION_KEY("session_key", "SELECT COUNT(*) FROM session_key WHERE 1 = 0"),
        SESSION_TOKEN("session_token", "SELECT COUNT(*) FROM session_token WHERE 1 = 0"),
        HOST_KEY("host_key", "SELECT COUNT(*) FROM host_key WHERE 1 = 0"),
        ADMIN_SESSION_POLICY("admin_session_policy", "SELECT COUNT(*) FROM admin_session_policy WHERE 1 = 0"),
        ADMIN_SESSION_FAMILY("admin_session_family", "SELECT COUNT(*) FROM admin_session_family WHERE 1 = 0"),
        ADMIN_SESSION_TOKEN("admin_session_token", "SELECT COUNT(*) FROM admin_session_token WHERE 1 = 0"),
        OAUTH_SIGNING_KEY("oauth_signing_key", "SELECT COUNT(*) FROM oauth_signing_key WHERE 1 = 0"),
        OAUTH_CLIENT("oauth_client", "SELECT COUNT(*) FROM oauth_client WHERE 1 = 0"),
        OAUTH_AUTH_CODE("oauth_auth_code", "SELECT COUNT(*) FROM oauth_auth_code WHERE 1 = 0"),
        OAUTH_TOKEN_FAMILY("oauth_token_family", "SELECT COUNT(*) FROM oauth_token_family WHERE 1 = 0"),
        OAUTH_REFRESH_TOKEN("oauth_refresh_token", "SELECT COUNT(*) FROM oauth_refresh_token WHERE 1 = 0"),
        OAUTH_TOKEN_POLICY("oauth_token_policy", "SELECT COUNT(*) FROM oauth_token_policy WHERE 1 = 0"),
        OAUTH_SETTING("oauth_setting", "SELECT COUNT(*) FROM oauth_setting WHERE 1 = 0"),
        OAUTH_KEY_REQUEST("oauth_key_request", "SELECT COUNT(*) FROM oauth_key_request WHERE 1 = 0"),
        OAUTH_PENDING_CONSENT("oauth_pending_consent", "SELECT COUNT(*) FROM oauth_pending_consent WHERE 1 = 0"),
        TEST_CI_TOKEN("test_ci_token", "SELECT COUNT(*) FROM test_ci_token WHERE 1 = 0"),
        TEST_OIDC_TRUST("test_oidc_trust", "SELECT COUNT(*) FROM test_oidc_trust WHERE 1 = 0"),
        TEST_OIDC_JTI("test_oidc_jti", "SELECT COUNT(*) FROM test_oidc_jti WHERE 1 = 0"),
        TEST_CI_EXCHANGE("test_ci_exchange", "SELECT COUNT(*) FROM test_ci_exchange WHERE 1 = 0"),
        HISTORY("history", "SELECT COUNT(*) FROM history WHERE 1 = 0"),
        HISTORY_MILESTONE("history_milestone", "SELECT COUNT(*) FROM history_milestone WHERE 1 = 0"),
        OWNER_AUDIT("owner_audit", "SELECT COUNT(*) FROM owner_audit WHERE 1 = 0"),
        DRIVER_AUDIT_KEY("driver_audit_key", "SELECT COUNT(*) FROM driver_audit_key WHERE 1 = 0"),
        OWNER_PASSKEY_USER("owner_passkey_user", "SELECT COUNT(*) FROM owner_passkey_user WHERE 1 = 0"),
        OWNER_PASSKEY("owner_passkey", "SELECT COUNT(*) FROM owner_passkey WHERE 1 = 0"),
        OWNER_PASSKEY_REVOCATION("owner_passkey_revocation", "SELECT COUNT(*) FROM owner_passkey_revocation WHERE 1 = 0"),
        OWNER_PASSKEY_CODE("owner_passkey_code", "SELECT COUNT(*) FROM owner_passkey_code WHERE 1 = 0"),
        OWNER_PASSKEY_COUNTER("owner_passkey_counter", "SELECT COUNT(*) FROM owner_passkey_counter WHERE 1 = 0"),
        ATTACHMENT("attachment", "SELECT COUNT(*) FROM attachment WHERE 1 = 0"),
        ATTACHMENT_FILE("attachment_file", "SELECT COUNT(*) FROM attachment_file WHERE 1 = 0"),
        ATTACHMENT_STORAGE("attachment_storage", "SELECT COUNT(*) FROM attachment_storage WHERE 1 = 0"),
        ATTACHMENT_LOCATION("attachment_location", "SELECT COUNT(*) FROM attachment_location WHERE 1 = 0"),
        UPLOAD_STAGING("upload_staging", "SELECT COUNT(*) FROM upload_staging WHERE 1 = 0"),
        UPLOAD_QUOTA_GATE("upload_quota_gate", "SELECT COUNT(*) FROM upload_quota_gate WHERE 1 = 0"),
        REQUEST_RECEIPT("request_receipt", "SELECT COUNT(*) FROM request_receipt WHERE 1 = 0"),
        WORK_RULE_LOCK("work_rule_lock", "SELECT COUNT(*) FROM work_rule_lock WHERE 1 = 0"),
        CODE_NAMESPACE("code_namespace", "SELECT COUNT(*) FROM code_namespace WHERE 1 = 0"),
        WORK_RULE_SET("work_rule_set", "SELECT COUNT(*) FROM work_rule_set WHERE 1 = 0"),
        WORK_RULE_SET_PROJECT("work_rule_set_project", "SELECT COUNT(*) FROM work_rule_set_project WHERE 1 = 0"),
        WORK_RULE("work_rule", "SELECT COUNT(*) FROM work_rule WHERE 1 = 0"),
        WORK_RULE_VER("work_rule_ver", "SELECT COUNT(*) FROM work_rule_ver WHERE 1 = 0"),
        WORK_RULE_VER_PHASE("work_rule_ver_phase", "SELECT COUNT(*) FROM work_rule_ver_phase WHERE 1 = 0"),
        WORK_RULE_REV("work_rule_rev", "SELECT COUNT(*) FROM work_rule_rev WHERE 1 = 0"),
        WORK_RULE_REV_ITEM("work_rule_rev_item", "SELECT COUNT(*) FROM work_rule_rev_item WHERE 1 = 0"),
        PROJECT_RULES_HEAD("project_rules_head", "SELECT COUNT(*) FROM project_rules_head WHERE 1 = 0"),
        PROJECT_RULES_REV("project_rules_rev", "SELECT COUNT(*) FROM project_rules_rev WHERE 1 = 0"),
        PROJECT_RULES_REV_SET("project_rules_rev_set", "SELECT COUNT(*) FROM project_rules_rev_set WHERE 1 = 0"),
        WORK_RULE_PROPOSAL("work_rule_proposal", "SELECT COUNT(*) FROM work_rule_proposal WHERE 1 = 0"),
        WORK_RULE_DRAFT("work_rule_draft", "SELECT COUNT(*) FROM work_rule_draft WHERE 1 = 0"),
        WORK_RULE_ACK("work_rule_ack", "SELECT COUNT(*) FROM work_rule_ack WHERE 1 = 0"),
        WORK_RULE_WAIVER("work_rule_waiver", "SELECT COUNT(*) FROM work_rule_waiver WHERE 1 = 0"),
        ISSUE_RULE_LINK("issue_rule_link", "SELECT COUNT(*) FROM issue_rule_link WHERE 1 = 0"),
        SCHEMA_HISTORY("schema_history", "SELECT COUNT(*) FROM schema_history WHERE 1 = 0");

        private final String table;
        private final String sql;
    }

    private static final Map<String, Probe> PROBES = Arrays.stream(Probe.values())
            .collect(Collectors.toUnmodifiableMap(probe -> probe.table, probe -> probe));

    /**
     * The statement that reads no row of {@code table}.
     *
     * @throws IllegalArgumentException when no statement is kept for the table
     */
    static String of(String table) {
        return probeFor(table).sql;
    }

    /**
     * Runs the fixed read statement for {@code table}.
     *
     * @throws IllegalArgumentException when no statement is kept for the table
     */
    static void execute(JdbcClient jdbc, String table) {
        jdbc.sql(probeFor(table).sql).query(Long.class).single();
    }

    /**
     * Runs the fixed read statements for {@code tables} as one statement, in one round trip to the database, which refuses it
     * when it refuses the read of any of them.
     *
     * @param tables at least one table
     * @throws IllegalArgumentException when no statement is kept for one of the tables
     */
    static void executeTogether(JdbcClient jdbc, List<String> tables) {
        StringBuilder sql = new StringBuilder(probeFor(tables.getFirst()).sql);
        for (String table : tables.subList(1, tables.size())) {
            sql.append(" UNION ALL ").append(probeFor(table).sql);
        }
        jdbc.sql(sql.toString()).query(Long.class).list();
    }

    private static Probe probeFor(String table) {
        Probe probe = PROBES.get(table);
        if (probe == null) {
            throw new IllegalArgumentException("no read probe for the table: " + table);
        }
        return probe;
    }

    /** The tables that have a statement. */
    static Set<String> tables() {
        return PROBES.keySet();
    }
}
