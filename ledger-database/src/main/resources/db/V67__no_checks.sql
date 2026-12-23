-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V67: the application checks the values that it writes, so the schema keeps the keys, the references and NOT NULL, and no CHECK.
-- The migrator drops the check of schema_history itself, before it records the first attempt: two migration runners coordinate on
-- that table, and altering it inside a migration would deadlock them.

ALTER TABLE admin_session_policy DROP CONSTRAINT ck_admin_session_policy_id;
ALTER TABLE admin_session_policy DROP CONSTRAINT ck_admin_session_policy_ttl;

ALTER TABLE adr DROP CONSTRAINT ck_adr_decided;
ALTER TABLE adr DROP CONSTRAINT ck_adr_no;
ALTER TABLE adr DROP CONSTRAINT ck_adr_superseded;
ALTER TABLE adr DROP CONSTRAINT ck_adr_superseded_self;

ALTER TABLE adr_link DROP CONSTRAINT ck_adr_link_target;

ALTER TABLE attachment_file DROP CONSTRAINT ck_attachment_file_numbers;

ALTER TABLE attachment_storage DROP CONSTRAINT ck_attachment_storage_numbers;

ALTER TABLE code_revision DROP CONSTRAINT ck_code_revision_id;

ALTER TABLE common_code DROP CONSTRAINT ck_cc_no_issue_rule;
ALTER TABLE common_code DROP CONSTRAINT ck_cc_no_tc_ms;
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_direction_group;

ALTER TABLE criterion_link DROP CONSTRAINT ck_criterion_link_target;

ALTER TABLE criterion_version_link DROP CONSTRAINT ck_cvl_history;
ALTER TABLE criterion_version_link DROP CONSTRAINT ck_cvl_name;

ALTER TABLE default_project DROP CONSTRAINT ck_default_project_id;

ALTER TABLE deliverable DROP CONSTRAINT ck_deliverable_check;

ALTER TABLE grant_preset DROP CONSTRAINT ck_grant_preset_expiry;
ALTER TABLE grant_preset DROP CONSTRAINT ck_grant_preset_version;

ALTER TABLE history DROP CONSTRAINT ck_history_correct;
ALTER TABLE history DROP CONSTRAINT ck_history_declared;
ALTER TABLE history DROP CONSTRAINT ck_history_imported_op;
ALTER TABLE history DROP CONSTRAINT ck_history_transition;
ALTER TABLE history DROP CONSTRAINT ck_history_verify;

ALTER TABLE host_key DROP CONSTRAINT ck_host_key_revoked;

ALTER TABLE issue DROP CONSTRAINT ck_issue_merged;
ALTER TABLE issue DROP CONSTRAINT ck_issue_merged_self;

ALTER TABLE issue_relation DROP CONSTRAINT ck_issue_relation_distinct;

ALTER TABLE milestone_item DROP CONSTRAINT ck_ms_item_kind;

ALTER TABLE oauth_client DROP CONSTRAINT ck_oauth_cli_revoked;
ALTER TABLE oauth_client DROP CONSTRAINT ck_oauth_cli_secret;

ALTER TABLE oauth_key_request DROP CONSTRAINT ck_oauth_key_req_done;

ALTER TABLE oauth_pending_consent DROP CONSTRAINT ck_oauth_pend_exp;

ALTER TABLE oauth_setting DROP CONSTRAINT ck_oauth_setting_dcr;
ALTER TABLE oauth_setting DROP CONSTRAINT ck_oauth_setting_id;
ALTER TABLE oauth_setting DROP CONSTRAINT ck_oauth_setting_max;
ALTER TABLE oauth_setting DROP CONSTRAINT ck_oauth_setting_prune;

ALTER TABLE oauth_signing_key DROP CONSTRAINT ck_oauth_skey_retired;

ALTER TABLE oauth_token_policy DROP CONSTRAINT ck_oauth_token_policy_access;
ALTER TABLE oauth_token_policy DROP CONSTRAINT ck_oauth_token_policy_id;
ALTER TABLE oauth_token_policy DROP CONSTRAINT ck_oauth_token_policy_pair;
ALTER TABLE oauth_token_policy DROP CONSTRAINT ck_oauth_token_policy_refresh;

ALTER TABLE owner_passkey DROP CONSTRAINT ck_owner_passkey_flags;

ALTER TABLE owner_passkey_counter DROP CONSTRAINT ck_passkey_counter_nonneg;

ALTER TABLE project DROP CONSTRAINT ck_project_active;
ALTER TABLE project DROP CONSTRAINT ck_project_verify_req;

ALTER TABLE project_attr DROP CONSTRAINT ck_project_attr_main;
ALTER TABLE project_attr DROP CONSTRAINT ck_project_attr_value;

ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_count;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_group;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_main;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_multi;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_req;
ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_sys;

ALTER TABLE project_rules_head DROP CONSTRAINT ck_prh_rev;
ALTER TABLE project_rules_head DROP CONSTRAINT ck_prh_ver;

ALTER TABLE project_rules_rev DROP CONSTRAINT ck_prr_rev;

ALTER TABLE project_rules_rev_set DROP CONSTRAINT ck_prrs_pos;

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_expiry;
ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_revoked;

ALTER TABLE session_key DROP CONSTRAINT ck_session_key_revoked;

ALTER TABLE session_token DROP CONSTRAINT ck_session_token_expiry;
ALTER TABLE session_token DROP CONSTRAINT ck_session_token_revoked;

ALTER TABLE spec DROP CONSTRAINT ck_spec_parent_self;

ALTER TABLE test_case DROP CONSTRAINT ck_test_case_no;
ALTER TABLE test_case DROP CONSTRAINT ck_test_case_ref;
ALTER TABLE test_case DROP CONSTRAINT ck_test_case_text;

ALTER TABLE test_case_milestone DROP CONSTRAINT ck_tcm_flags;

ALTER TABLE test_case_seq DROP CONSTRAINT ck_tcseq_no;

ALTER TABLE test_case_state DROP CONSTRAINT ck_tcs_flaky;
ALTER TABLE test_case_state DROP CONSTRAINT ck_tcs_non_ci_flaky;

ALTER TABLE test_case_test DROP CONSTRAINT ck_tct_values;

ALTER TABLE test_case_waiver DROP CONSTRAINT ck_tcw_decided;
ALTER TABLE test_case_waiver DROP CONSTRAINT ck_tcw_version;

ALTER TABLE test_ci_exchange DROP CONSTRAINT ck_test_ci_exchange_exp;
ALTER TABLE test_ci_exchange DROP CONSTRAINT ck_test_ci_exchange_scope;

ALTER TABLE test_ci_token DROP CONSTRAINT ck_test_ci_token_exp;
ALTER TABLE test_ci_token DROP CONSTRAINT ck_test_ci_token_revoked;
ALTER TABLE test_ci_token DROP CONSTRAINT ck_test_ci_token_scope;

ALTER TABLE test_completion_waiver DROP CONSTRAINT ck_tcwv_counts;

ALTER TABLE test_ingest DROP CONSTRAINT ck_ting_ms;
ALTER TABLE test_ingest DROP CONSTRAINT ck_ting_size;
ALTER TABLE test_ingest DROP CONSTRAINT ck_ting_unlink;

ALTER TABLE test_ingest_file DROP CONSTRAINT ck_tif_numbers;

ALTER TABLE test_ms_summary DROP CONSTRAINT ck_tms_counts;

ALTER TABLE test_oidc_trust DROP CONSTRAINT ck_test_oidc_trust_priv;
ALTER TABLE test_oidc_trust DROP CONSTRAINT ck_test_oidc_trust_sync;
ALTER TABLE test_oidc_trust DROP CONSTRAINT ck_test_oidc_trust_ver;

ALTER TABLE test_result DROP CONSTRAINT ck_tres_flaky;
ALTER TABLE test_result DROP CONSTRAINT ck_tres_numbers;
ALTER TABLE test_result DROP CONSTRAINT ck_tres_parts;

ALTER TABLE test_result_part DROP CONSTRAINT ck_trp_duration;
ALTER TABLE test_result_part DROP CONSTRAINT ck_trp_flaky;

ALTER TABLE test_run DROP CONSTRAINT ck_trun_counts;
ALTER TABLE test_run DROP CONSTRAINT ck_trun_published;

ALTER TABLE test_run_shard DROP CONSTRAINT ck_trs_numbers;

ALTER TABLE test_selector DROP CONSTRAINT ck_tsel_no;

ALTER TABLE upload_quota_gate DROP CONSTRAINT ck_upload_quota_gate_bytes;
ALTER TABLE upload_quota_gate DROP CONSTRAINT ck_upload_quota_gate_id;

ALTER TABLE upload_staging DROP CONSTRAINT ck_upload_staging_seq;
ALTER TABLE upload_staging DROP CONSTRAINT ck_upload_staging_sizes;

ALTER TABLE verification DROP CONSTRAINT ck_verification_no;
ALTER TABLE verification DROP CONSTRAINT ck_verification_time;

ALTER TABLE verification_item DROP CONSTRAINT ck_vi_no;
ALTER TABLE verification_item DROP CONSTRAINT ck_vi_rule_pair;

ALTER TABLE verification_target DROP CONSTRAINT ck_vt_target;

ALTER TABLE work_rule DROP CONSTRAINT ck_wr_ver;

ALTER TABLE work_rule_ack DROP CONSTRAINT ck_wra_rev;

ALTER TABLE work_rule_draft DROP CONSTRAINT ck_wrd_action;
ALTER TABLE work_rule_draft DROP CONSTRAINT ck_wrd_ver;

ALTER TABLE work_rule_lock DROP CONSTRAINT ck_work_rule_lock_id;

ALTER TABLE work_rule_proposal DROP CONSTRAINT ck_wrp_action;
ALTER TABLE work_rule_proposal DROP CONSTRAINT ck_wrp_ver;

ALTER TABLE work_rule_rev DROP CONSTRAINT ck_wrr_delegated;
ALTER TABLE work_rule_rev DROP CONSTRAINT ck_wrr_rev;

ALTER TABLE work_rule_set DROP CONSTRAINT ck_wrs_all_proj;
ALTER TABLE work_rule_set DROP CONSTRAINT ck_wrs_counters;
ALTER TABLE work_rule_set DROP CONSTRAINT ck_wrs_kind;

ALTER TABLE work_rule_ver DROP CONSTRAINT ck_wrv_self_ovr;
ALTER TABLE work_rule_ver DROP CONSTRAINT ck_wrv_ver;

ALTER TABLE work_rule_waiver DROP CONSTRAINT ck_wrw_rev;
