-- Least-privilege grants for the application account, the one account of the MCP server, the admin web and the owner commands
-- of ledger-cli (operator step: `ledger-cli migrate --app-account=<account>` applies it through the DDL account, after the
-- schema and again after every upgrade). ${dml_account} is replaced by the account name. ANSI GRANT only. The account gets no DDL right, no UPDATE or
-- DELETE on history, attachment, attachment_file, attachment_storage, the verification tables and schema_history, no DELETE except on link tables, project_attr (the values of an attribute are replaced), upload_staging, and retention-pruned session and OAuth tables, and only SELECT on
-- criterion_version_link (the archive of 12.x criterion links to other versions, written by the owner account).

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
GRANT SELECT, INSERT, UPDATE ON milestone_criterion TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON criterion_link TO ${dml_account};
GRANT SELECT ON criterion_version_link TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON adr TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON adr_link TO ${dml_account};
GRANT SELECT, INSERT ON verification TO ${dml_account};
GRANT SELECT, INSERT ON verification_target TO ${dml_account};
GRANT SELECT, INSERT ON verification_item TO ${dml_account};
GRANT SELECT, INSERT ON verification_evidence TO ${dml_account};
GRANT SELECT, INSERT ON verification_retraction TO ${dml_account};
GRANT SELECT, INSERT ON verification_waiver TO ${dml_account};
GRANT SELECT, INSERT, UPDATE ON session_grant TO ${dml_account};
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
GRANT SELECT, INSERT ON history TO ${dml_account};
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
GRANT SELECT, INSERT, UPDATE ON project_attr_def TO ${dml_account};
GRANT SELECT, INSERT, DELETE ON project_attr TO ${dml_account};
GRANT SELECT ON schema_history TO ${dml_account};
