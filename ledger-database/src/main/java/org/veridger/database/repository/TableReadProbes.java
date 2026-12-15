// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Map;
import java.util.Set;

/**
 * The statement that reads no row of each table the grant template gives the application account, one fixed text per table:
 * the start check runs these statements as they are written here and never puts a table name into a statement. The tables are
 * those of {@code db-templates/dml-grants.sql}; a test compares the two, so a table the template grants without a statement
 * here, or a statement here for a table the template does not grant, fails the build.
 */
final class TableReadProbes {

    private static final Map<String, String> PROBES = Map.ofEntries(
            Map.entry("project", "SELECT COUNT(*) FROM project WHERE 1 = 0"),
            Map.entry("default_project", "SELECT COUNT(*) FROM default_project WHERE 1 = 0"),
            Map.entry("milestone", "SELECT COUNT(*) FROM milestone WHERE 1 = 0"),
            Map.entry("milestone_item", "SELECT COUNT(*) FROM milestone_item WHERE 1 = 0"),
            Map.entry("common_code", "SELECT COUNT(*) FROM common_code WHERE 1 = 0"),
            Map.entry("code_revision", "SELECT COUNT(*) FROM code_revision WHERE 1 = 0"),
            Map.entry("project_attr_def", "SELECT COUNT(*) FROM project_attr_def WHERE 1 = 0"),
            Map.entry("project_attr", "SELECT COUNT(*) FROM project_attr WHERE 1 = 0"),
            Map.entry("test_case", "SELECT COUNT(*) FROM test_case WHERE 1 = 0"),
            Map.entry("test_plan_rev", "SELECT COUNT(*) FROM test_plan_rev WHERE 1 = 0"),
            Map.entry("test_plan_decision", "SELECT COUNT(*) FROM test_plan_decision WHERE 1 = 0"),
            Map.entry("test_plan_head", "SELECT COUNT(*) FROM test_plan_head WHERE 1 = 0"),
            Map.entry("test_plan_member", "SELECT COUNT(*) FROM test_plan_member WHERE 1 = 0"),
            Map.entry("test_plan_diff", "SELECT COUNT(*) FROM test_plan_diff WHERE 1 = 0"),
            Map.entry("test_case_alias", "SELECT COUNT(*) FROM test_case_alias WHERE 1 = 0"),
            Map.entry("test_selector", "SELECT COUNT(*) FROM test_selector WHERE 1 = 0"),
            Map.entry("test_scope_member", "SELECT COUNT(*) FROM test_scope_member WHERE 1 = 0"),
            Map.entry("test_run", "SELECT COUNT(*) FROM test_run WHERE 1 = 0"),
            Map.entry("test_run_shard", "SELECT COUNT(*) FROM test_run_shard WHERE 1 = 0"),
            Map.entry("test_result", "SELECT COUNT(*) FROM test_result WHERE 1 = 0"),
            Map.entry("test_case_state", "SELECT COUNT(*) FROM test_case_state WHERE 1 = 0"),
            Map.entry("test_ms_summary", "SELECT COUNT(*) FROM test_ms_summary WHERE 1 = 0"),
            Map.entry("test_case_waiver", "SELECT COUNT(*) FROM test_case_waiver WHERE 1 = 0"),
            Map.entry("test_completion_waiver", "SELECT COUNT(*) FROM test_completion_waiver WHERE 1 = 0"),
            Map.entry("test_ingest", "SELECT COUNT(*) FROM test_ingest WHERE 1 = 0"),
            Map.entry("test_ingest_file", "SELECT COUNT(*) FROM test_ingest_file WHERE 1 = 0"),
            Map.entry("id_counter", "SELECT COUNT(*) FROM id_counter WHERE 1 = 0"),
            Map.entry("task", "SELECT COUNT(*) FROM task WHERE 1 = 0"),
            Map.entry("spec", "SELECT COUNT(*) FROM spec WHERE 1 = 0"),
            Map.entry("issue", "SELECT COUNT(*) FROM issue WHERE 1 = 0"),
            Map.entry("deliverable", "SELECT COUNT(*) FROM deliverable WHERE 1 = 0"),
            Map.entry("issue_case", "SELECT COUNT(*) FROM issue_case WHERE 1 = 0"),
            Map.entry("issue_task", "SELECT COUNT(*) FROM issue_task WHERE 1 = 0"),
            Map.entry("issue_spec", "SELECT COUNT(*) FROM issue_spec WHERE 1 = 0"),
            Map.entry("spec_task", "SELECT COUNT(*) FROM spec_task WHERE 1 = 0"),
            Map.entry("issue_relation", "SELECT COUNT(*) FROM issue_relation WHERE 1 = 0"),
            Map.entry("milestone_criterion", "SELECT COUNT(*) FROM milestone_criterion WHERE 1 = 0"),
            Map.entry("criterion_link", "SELECT COUNT(*) FROM criterion_link WHERE 1 = 0"),
            Map.entry("criterion_version_link", "SELECT COUNT(*) FROM criterion_version_link WHERE 1 = 0"),
            Map.entry("adr", "SELECT COUNT(*) FROM adr WHERE 1 = 0"),
            Map.entry("adr_link", "SELECT COUNT(*) FROM adr_link WHERE 1 = 0"),
            Map.entry("verification", "SELECT COUNT(*) FROM verification WHERE 1 = 0"),
            Map.entry("verification_target", "SELECT COUNT(*) FROM verification_target WHERE 1 = 0"),
            Map.entry("verification_item", "SELECT COUNT(*) FROM verification_item WHERE 1 = 0"),
            Map.entry("verification_evidence", "SELECT COUNT(*) FROM verification_evidence WHERE 1 = 0"),
            Map.entry("verification_retraction", "SELECT COUNT(*) FROM verification_retraction WHERE 1 = 0"),
            Map.entry("verification_waiver", "SELECT COUNT(*) FROM verification_waiver WHERE 1 = 0"),
            Map.entry("session_grant", "SELECT COUNT(*) FROM session_grant WHERE 1 = 0"),
            Map.entry("grant_preset", "SELECT COUNT(*) FROM grant_preset WHERE 1 = 0"),
            Map.entry("grant_preset_scope", "SELECT COUNT(*) FROM grant_preset_scope WHERE 1 = 0"),
            Map.entry("ledger_session", "SELECT COUNT(*) FROM ledger_session WHERE 1 = 0"),
            Map.entry("session_key", "SELECT COUNT(*) FROM session_key WHERE 1 = 0"),
            Map.entry("session_token", "SELECT COUNT(*) FROM session_token WHERE 1 = 0"),
            Map.entry("host_key", "SELECT COUNT(*) FROM host_key WHERE 1 = 0"),
            Map.entry("admin_session_policy", "SELECT COUNT(*) FROM admin_session_policy WHERE 1 = 0"),
            Map.entry("admin_session_family", "SELECT COUNT(*) FROM admin_session_family WHERE 1 = 0"),
            Map.entry("admin_session_token", "SELECT COUNT(*) FROM admin_session_token WHERE 1 = 0"),
            Map.entry("oauth_signing_key", "SELECT COUNT(*) FROM oauth_signing_key WHERE 1 = 0"),
            Map.entry("oauth_client", "SELECT COUNT(*) FROM oauth_client WHERE 1 = 0"),
            Map.entry("oauth_auth_code", "SELECT COUNT(*) FROM oauth_auth_code WHERE 1 = 0"),
            Map.entry("oauth_token_family", "SELECT COUNT(*) FROM oauth_token_family WHERE 1 = 0"),
            Map.entry("oauth_refresh_token", "SELECT COUNT(*) FROM oauth_refresh_token WHERE 1 = 0"),
            Map.entry("oauth_token_policy", "SELECT COUNT(*) FROM oauth_token_policy WHERE 1 = 0"),
            Map.entry("oauth_setting", "SELECT COUNT(*) FROM oauth_setting WHERE 1 = 0"),
            Map.entry("oauth_key_request", "SELECT COUNT(*) FROM oauth_key_request WHERE 1 = 0"),
            Map.entry("oauth_pending_consent", "SELECT COUNT(*) FROM oauth_pending_consent WHERE 1 = 0"),
            Map.entry("test_ci_token", "SELECT COUNT(*) FROM test_ci_token WHERE 1 = 0"),
            Map.entry("test_oidc_trust", "SELECT COUNT(*) FROM test_oidc_trust WHERE 1 = 0"),
            Map.entry("test_oidc_jti", "SELECT COUNT(*) FROM test_oidc_jti WHERE 1 = 0"),
            Map.entry("test_ci_exchange", "SELECT COUNT(*) FROM test_ci_exchange WHERE 1 = 0"),
            Map.entry("history", "SELECT COUNT(*) FROM history WHERE 1 = 0"),
            Map.entry("owner_audit", "SELECT COUNT(*) FROM owner_audit WHERE 1 = 0"),
            Map.entry("driver_audit_key", "SELECT COUNT(*) FROM driver_audit_key WHERE 1 = 0"),
            Map.entry("owner_passkey_user", "SELECT COUNT(*) FROM owner_passkey_user WHERE 1 = 0"),
            Map.entry("owner_passkey", "SELECT COUNT(*) FROM owner_passkey WHERE 1 = 0"),
            Map.entry("owner_passkey_revocation", "SELECT COUNT(*) FROM owner_passkey_revocation WHERE 1 = 0"),
            Map.entry("owner_passkey_code", "SELECT COUNT(*) FROM owner_passkey_code WHERE 1 = 0"),
            Map.entry("owner_passkey_counter", "SELECT COUNT(*) FROM owner_passkey_counter WHERE 1 = 0"),
            Map.entry("attachment", "SELECT COUNT(*) FROM attachment WHERE 1 = 0"),
            Map.entry("attachment_file", "SELECT COUNT(*) FROM attachment_file WHERE 1 = 0"),
            Map.entry("attachment_storage", "SELECT COUNT(*) FROM attachment_storage WHERE 1 = 0"),
            Map.entry("attachment_location", "SELECT COUNT(*) FROM attachment_location WHERE 1 = 0"),
            Map.entry("upload_staging", "SELECT COUNT(*) FROM upload_staging WHERE 1 = 0"),
            Map.entry("upload_quota_gate", "SELECT COUNT(*) FROM upload_quota_gate WHERE 1 = 0"),
            Map.entry("request_receipt", "SELECT COUNT(*) FROM request_receipt WHERE 1 = 0"),
            Map.entry("work_rule_lock", "SELECT COUNT(*) FROM work_rule_lock WHERE 1 = 0"),
            Map.entry("code_namespace", "SELECT COUNT(*) FROM code_namespace WHERE 1 = 0"),
            Map.entry("work_rule_set", "SELECT COUNT(*) FROM work_rule_set WHERE 1 = 0"),
            Map.entry("work_rule_set_project", "SELECT COUNT(*) FROM work_rule_set_project WHERE 1 = 0"),
            Map.entry("work_rule", "SELECT COUNT(*) FROM work_rule WHERE 1 = 0"),
            Map.entry("work_rule_ver", "SELECT COUNT(*) FROM work_rule_ver WHERE 1 = 0"),
            Map.entry("work_rule_ver_phase", "SELECT COUNT(*) FROM work_rule_ver_phase WHERE 1 = 0"),
            Map.entry("work_rule_rev", "SELECT COUNT(*) FROM work_rule_rev WHERE 1 = 0"),
            Map.entry("work_rule_rev_item", "SELECT COUNT(*) FROM work_rule_rev_item WHERE 1 = 0"),
            Map.entry("project_rules_head", "SELECT COUNT(*) FROM project_rules_head WHERE 1 = 0"),
            Map.entry("project_rules_rev", "SELECT COUNT(*) FROM project_rules_rev WHERE 1 = 0"),
            Map.entry("project_rules_rev_set", "SELECT COUNT(*) FROM project_rules_rev_set WHERE 1 = 0"),
            Map.entry("work_rule_proposal", "SELECT COUNT(*) FROM work_rule_proposal WHERE 1 = 0"),
            Map.entry("work_rule_draft", "SELECT COUNT(*) FROM work_rule_draft WHERE 1 = 0"),
            Map.entry("work_rule_ack", "SELECT COUNT(*) FROM work_rule_ack WHERE 1 = 0"),
            Map.entry("work_rule_waiver", "SELECT COUNT(*) FROM work_rule_waiver WHERE 1 = 0"),
            Map.entry("issue_rule_link", "SELECT COUNT(*) FROM issue_rule_link WHERE 1 = 0"),
            Map.entry("schema_history", "SELECT COUNT(*) FROM schema_history WHERE 1 = 0"));

    private TableReadProbes() {
    }

    /**
     * The statement that reads no row of {@code table}.
     *
     * @throws IllegalArgumentException when no statement is kept for the table
     */
    static String of(String table) {
        String probe = PROBES.get(table);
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
