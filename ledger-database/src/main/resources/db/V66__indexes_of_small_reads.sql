-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V66: indexes that cost time at every write and save too few rows at a read are dropped, and one index loses a column.

-- 1. Lists of one project by owner, state or category, newest first. ix_*_project gives the rows of the project in that
--    order and the list filters them; ix_*_proj_stat_id still finds the rows of one state.
DROP INDEX ix_issue_proj_owner;
DROP INDEX ix_spec_proj_owner;
DROP INDEX ix_task_proj_owner;
DROP INDEX ix_issue_proj_stat_cre;
DROP INDEX ix_spec_proj_stat_cre;
DROP INDEX ix_task_proj_stat_cre;
DROP INDEX ix_issue_proj_cat_cre;

-- 2. Short lists that the key of the same table reads as a whole: the decision records and the milestones of a project, and
--    the criteria of a milestone.
DROP INDEX ix_adr_status;
DROP INDEX ix_milestone_proj_stat;
DROP INDEX ix_crit_proj_msid_stat;

-- 3. Small tables that are read now and then.
DROP INDEX ix_issue_relation_kind;
DROP INDEX ix_project_attr_code;
DROP INDEX ix_grant_live_scope;
DROP INDEX ix_oauth_tfam_author;
DROP INDEX ix_oauth_key_req_time;

-- 4. Maintenance commands that go through all or nearly all rows of the table.
DROP INDEX ix_attachment_created;
DROP INDEX ix_att_storage_key;

-- 5. pk_test_case_state serves every read by milestone, since each one names the project too. No read finds the deliverables
--    that one author recorded.
DROP INDEX ix_tcs_milestone;
DROP INDEX ix_deliverable_rec;

-- 6. No read uses created_at. The index stays for the count of the waiting requests of a client and for the foreign key.
DROP INDEX ix_oauth_pend_client;
CREATE INDEX ix_oauth_pend_client ON oauth_pending_consent (client_id);
