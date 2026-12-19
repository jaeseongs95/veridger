-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V58: the value lists of the enumerated columns have one source, the Java enums of the code. Each CHECK dropped here
-- listed exactly the constants of one enum (checked against the compiled enums when this file was written), so every new
-- constant needed a migration that rewrote the whole list, which a change could forget and which locks and revalidates
-- the table. The application writes these columns only from the enum types and validates its input before it writes.
-- The CHECKs that state a rule rather than repeat an enum stay: a subset of an enum, a value list that no enum holds, and
-- every rule over more than one column. The check of schema_history stays as well: the migration runners coordinate on that
-- table, and altering it inside a migration deadlocks two runners that migrate at the same time.

ALTER TABLE admin_session_family DROP CONSTRAINT ck_admin_sess_method;
ALTER TABLE admin_session_family DROP CONSTRAINT ck_admin_sess_rev_reason;
ALTER TABLE adr DROP CONSTRAINT ck_adr_status;
ALTER TABLE code_namespace DROP CONSTRAINT ck_code_namespace_kind;
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_direction;
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_group;
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_state;
ALTER TABLE criterion_version_link DROP CONSTRAINT ck_cvl_source;
ALTER TABLE deliverable DROP CONSTRAINT ck_deliverable_origin;
ALTER TABLE deliverable DROP CONSTRAINT ck_deliverable_result;
ALTER TABLE deliverable DROP CONSTRAINT ck_deliverable_target;
ALTER TABLE history DROP CONSTRAINT ck_history_assurance;
ALTER TABLE history DROP CONSTRAINT ck_history_entity;
ALTER TABLE history DROP CONSTRAINT ck_history_op;
ALTER TABLE id_counter DROP CONSTRAINT ck_id_counter_name;
ALTER TABLE issue DROP CONSTRAINT ck_issue_status;
ALTER TABLE milestone DROP CONSTRAINT ck_milestone_status;
ALTER TABLE milestone_criterion DROP CONSTRAINT ck_criterion_state;
ALTER TABLE oauth_client DROP CONSTRAINT ck_oauth_cli_auth_method;
ALTER TABLE oauth_client DROP CONSTRAINT ck_oauth_cli_reg_kind;
ALTER TABLE oauth_setting DROP CONSTRAINT ck_oauth_setting_state;
ALTER TABLE oauth_signing_key DROP CONSTRAINT ck_oauth_skey_state;
ALTER TABLE oauth_token_family DROP CONSTRAINT ck_oauth_tfam_reason;
ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_state;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_type;
ALTER TABLE request_receipt DROP CONSTRAINT ck_receipt_operation;
ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
ALTER TABLE spec DROP CONSTRAINT ck_spec_status;
ALTER TABLE task DROP CONSTRAINT ck_task_state;
ALTER TABLE test_case DROP CONSTRAINT ck_test_case_prio;
ALTER TABLE test_case DROP CONSTRAINT ck_test_case_state;
ALTER TABLE test_case_state DROP CONSTRAINT ck_tcs_non_ci_outcome;
ALTER TABLE test_case_state DROP CONSTRAINT ck_tcs_outcome;
ALTER TABLE test_case_waiver DROP CONSTRAINT ck_tcw_kind;
ALTER TABLE test_case_waiver DROP CONSTRAINT ck_tcw_state;
ALTER TABLE test_completion_waiver DROP CONSTRAINT ck_tcwv_target;
ALTER TABLE test_ingest DROP CONSTRAINT ck_ting_format;
ALTER TABLE test_ingest DROP CONSTRAINT ck_ting_state;
ALTER TABLE test_oidc_trust DROP CONSTRAINT ck_test_oidc_trust_state;
ALTER TABLE test_result DROP CONSTRAINT ck_tres_outcome;
ALTER TABLE test_run DROP CONSTRAINT ck_trun_source;
ALTER TABLE test_run DROP CONSTRAINT ck_trun_state;
ALTER TABLE test_scope_member DROP CONSTRAINT ck_tsm_owner;
ALTER TABLE test_selector DROP CONSTRAINT ck_tsel_kind;
ALTER TABLE test_selector DROP CONSTRAINT ck_tsel_mode;
ALTER TABLE test_selector DROP CONSTRAINT ck_tsel_owner;
ALTER TABLE upload_staging DROP CONSTRAINT ck_upload_staging_state;
ALTER TABLE verification DROP CONSTRAINT ck_verification_verdict;
ALTER TABLE verification_item DROP CONSTRAINT ck_vi_outcome;
ALTER TABLE verification_waiver DROP CONSTRAINT ck_vw_target;
ALTER TABLE work_rule DROP CONSTRAINT ck_wr_state;
ALTER TABLE work_rule_draft DROP CONSTRAINT ck_wrd_level;
ALTER TABLE work_rule_draft DROP CONSTRAINT ck_wrd_role;
ALTER TABLE work_rule_proposal DROP CONSTRAINT ck_wrp_level;
ALTER TABLE work_rule_proposal DROP CONSTRAINT ck_wrp_role;
ALTER TABLE work_rule_proposal DROP CONSTRAINT ck_wrp_state;
ALTER TABLE work_rule_set DROP CONSTRAINT ck_wrs_state;
ALTER TABLE work_rule_ver DROP CONSTRAINT ck_wrv_level;
ALTER TABLE work_rule_ver DROP CONSTRAINT ck_wrv_role;
ALTER TABLE work_rule_ver_phase DROP CONSTRAINT ck_wrvp_phase;
ALTER TABLE work_rule_waiver DROP CONSTRAINT ck_wrw_target;
