-- Least-privilege grants for the application account shared by the MCP server, the admin web, and ledger-server-tool owner commands.
-- Operators apply this template with `ledger-server-tool migrate --app-account=<account>` through the DDL account after creating
-- the schema and after every upgrade.
-- ${dml_account} is replaced by the account name. Only GRANT statements are used.
-- The account gets no DDL rights.
-- It gets no UPDATE or DELETE on history, attachment, attachment_file, attachment_storage, the verification tables,
-- the write-once test tables (aliases, shards, and completion waivers), or schema_history.
-- It gets UPDATE but no DELETE on test_result: the files of one open run that hold the same case are merged into one result.
-- It gets DELETE only on link tables, project_attr (attribute values are replaced), test_case_milestone, test_case_state,
-- the tests of a case, the parts of a test result, test case selectors, scope members, scope drops and requests to have a case back
-- (these last two also UPDATE: a renumbering of the cases moves them to the new number), stored test upload chunks,
-- upload_staging, retention-pruned session and OAuth tables, and owner-managed grant preset tables.
-- It gets MAINTAIN, a right of PostgreSQL and the one here that ANSI does not name, only on test_case, test_case_milestone and
-- test_case_state: a large sync refreshes the planner statistics of these tables (ANALYZE) in its own transaction, and
-- PostgreSQL skips the ANALYZE of an account without this right.

GRANT SELECT, INSERT, UPDATE ON project TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON milestone TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON milestone_item TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON common_code TO ${dml_account};
GRANT SELECT, UPDATE ON code_revision TO ${dml_account};
GRANT SELECT, UPDATE ON id_counter TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON task TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON spec TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON issue TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON deliverable TO ${dml_account};
GRANT SELECT, INSERT ON issue_case TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON issue_task TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON issue_spec TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON spec_task TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON issue_relation TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON adr TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON adr_link TO ${dml_account};
GRANT SELECT, INSERT ON verification TO ${dml_account};
GRANT SELECT, INSERT ON verification_target TO ${dml_account};
GRANT SELECT, INSERT ON verification_item TO ${dml_account};
GRANT SELECT, INSERT ON verification_evidence TO ${dml_account};
GRANT SELECT, INSERT ON verification_retraction TO ${dml_account};
GRANT SELECT, INSERT ON verification_waiver TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON session_grant TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON grant_preset TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON grant_preset_scope TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON ledger_session TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON session_key TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON session_token TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON host_key TO ${dml_account};
GRANT SELECT, UPDATE ON admin_session_policy TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON admin_session_family TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON admin_session_token TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON oauth_signing_key TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON oauth_client TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON oauth_auth_code TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON oauth_token_family TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON oauth_refresh_token TO ${dml_account};
GRANT SELECT, UPDATE ON oauth_token_policy TO ${dml_account};
GRANT SELECT, UPDATE ON oauth_setting TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON oauth_key_request TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON oauth_pending_consent TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_ci_token TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_oidc_trust TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_oidc_jti TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON test_ci_exchange TO ${dml_account};
GRANT SELECT, INSERT ON history TO ${dml_account};
GRANT SELECT, INSERT ON history_milestone TO ${dml_account};
GRANT SELECT, INSERT ON owner_audit TO ${dml_account};
GRANT SELECT, INSERT ON driver_audit_key TO ${dml_account};
GRANT SELECT, INSERT ON owner_passkey_user TO ${dml_account};
GRANT SELECT, INSERT ON owner_passkey TO ${dml_account};
GRANT SELECT, INSERT ON owner_passkey_revocation TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON owner_passkey_code TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON owner_passkey_counter TO ${dml_account};
GRANT SELECT, INSERT ON attachment TO ${dml_account};
GRANT SELECT, INSERT ON attachment_file TO ${dml_account};
GRANT SELECT, INSERT ON attachment_storage TO ${dml_account};
GRANT SELECT, INSERT ON attachment_location TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON upload_staging TO ${dml_account};
GRANT SELECT, UPDATE ON upload_quota_gate TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON request_receipt TO ${dml_account};
GRANT SELECT, INSERT ON review_guidelines TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON project_attr_def TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON project_attr TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_case_seq TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, MAINTAIN ON test_case TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE, MAINTAIN ON test_case_milestone TO ${dml_account};
GRANT SELECT, INSERT ON test_case_alias TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON test_case_test TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_tag TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_case_tag TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON test_link TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_item_drop TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_item_demand TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON purpose TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_scope_member TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON test_scope_drop TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON test_case_demand TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_run TO ${dml_account};
GRANT SELECT, INSERT ON test_run_coverage TO ${dml_account};
GRANT SELECT, INSERT ON test_run_shard TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_result TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_result_part TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE, MAINTAIN ON test_case_state TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_ms_summary TO ${dml_account};
GRANT SELECT, INSERT ON test_completion_waiver TO ${dml_account};
GRANT SELECT, INSERT ON test_completion_waiver_milestone TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON test_ingest TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON test_ingest_file TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON test_job TO ${dml_account};
GRANT SELECT, UPDATE ON work_rule_lock TO ${dml_account};
GRANT SELECT, INSERT ON code_namespace TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON work_rule_set TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON work_rule_set_project TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON work_rule TO ${dml_account};
GRANT SELECT, INSERT ON work_rule_ver TO ${dml_account};
GRANT SELECT, INSERT ON work_rule_ver_phase TO ${dml_account};
GRANT SELECT, INSERT ON work_rule_rev TO ${dml_account};
GRANT SELECT, INSERT ON work_rule_rev_item TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON project_rules_head TO ${dml_account};
GRANT SELECT, INSERT ON project_rules_rev TO ${dml_account};
GRANT SELECT, INSERT ON project_rules_rev_set TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON work_rule_proposal TO ${dml_account};
GRANT SELECT, INSERT, UPDATE, DELETE ON work_rule_draft TO ${dml_account};
GRANT SELECT, INSERT ON work_rule_ack TO ${dml_account};
GRANT SELECT, INSERT ON work_rule_waiver TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON issue_rule_link TO ${dml_account};
GRANT SELECT, UPDATE ON default_project TO ${dml_account};
GRANT SELECT ON schema_history TO ${dml_account};
