-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V63: indexes that no read needs are dropped. Each one only cost time at every write of its table.

-- 1. The same columns in the same order as the primary key or a unique constraint of the table.
DROP INDEX ix_test_case_proj_kind;
DROP INDEX ix_wra_proj_author;
DROP INDEX ix_upload_staging_bundle;

-- 2. The first columns of a longer index: ix_issue_proj_stat_id, ix_spec_proj_stat_id, ix_task_proj_stat_id and
--    ix_crit_proj_stat_id serve the counts by state as well.
DROP INDEX ix_issue_status;
DROP INDEX ix_spec_status;
DROP INDEX ix_task_state;
DROP INDEX ix_criterion_state;

-- 3. No screen, tool or command reads by these columns.
DROP INDEX ix_deliverable_attach;
DROP INDEX ix_verification_perf;
DROP INDEX ix_tcwv_project;
DROP INDEX ix_wrw_project;
DROP INDEX ix_tcs_proj_case;
DROP INDEX ix_test_ci_token_exp;
DROP INDEX ix_attachment_author;
DROP INDEX ix_owner_audit_actor;
