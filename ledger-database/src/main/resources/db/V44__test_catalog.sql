-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V44: the catalog of test cases of a project and the plan of test cases of a milestone.
--
-- A test case is one stable key of a project (the identity that the test engine gives the test, normalized); key_hash is the
-- SHA-256 of the normalized key and is unique within the project. The row of a case is never deleted: a case that leaves a
-- plan only stops being a member of later revisions.
--
-- A milestone has one plan, kept as immutable revisions: a revision is written once with its members and its difference from
-- the revision before it, and never changed. A revision that would shrink a scope or remove many cases is written HELD and
-- waits for a reviewer; the decision (publish or abandon) is a row of test_plan_decision, so the revision itself stays as it
-- was written. test_plan_head is the one row of a milestone that a publication locks; head_seq is the publication sequence
-- at which the head moved, so results published before it do not count for the new head.
--
-- Projects that exist before this file have test cases off (the attribute test_cases), so nothing here changes their
-- behaviour.

ALTER TABLE project ADD COLUMN next_tc_no BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE project ADD COLUMN next_tp_no BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE project ADD COLUMN next_tr_no BIGINT DEFAULT 0 NOT NULL;

CREATE TABLE test_case (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  case_no BIGINT NOT NULL,
  case_key VARCHAR(2000) NOT NULL,
  key_hash VARCHAR(64) NOT NULL,
  framework VARCHAR(32),
  display_name VARCHAR(500),
  source_path VARCHAR(1000),
  case_tags VARCHAR(1000),
  first_rev_id VARCHAR(120) NOT NULL,
  state VARCHAR(10) NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case PRIMARY KEY (id),
  CONSTRAINT uq_test_case_hash UNIQUE (project_id, key_hash),
  CONSTRAINT uq_test_case_no UNIQUE (project_id, case_no),
  CONSTRAINT fk_test_case_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_test_case_state CHECK (state IN ('ACTIVE', 'RETIRED')),
  CONSTRAINT ck_test_case_no CHECK (case_no > 0)
);

CREATE TABLE test_plan_rev (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  rev_no BIGINT NOT NULL,
  parent_rev_id VARCHAR(120),
  manifest_sha256 VARCHAR(64) NOT NULL,
  source_ref VARCHAR(200),
  member_count INTEGER NOT NULL,
  added_count INTEGER NOT NULL,
  removed_count INTEGER NOT NULL,
  renamed_count INTEGER NOT NULL,
  disabled_count INTEGER NOT NULL,
  state VARCHAR(10) NOT NULL,
  held_reason VARCHAR(1000),
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_plan_rev PRIMARY KEY (id),
  CONSTRAINT uq_test_plan_rev_no UNIQUE (project_id, rev_no),
  CONSTRAINT fk_tpr_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tpr_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_tpr_parent FOREIGN KEY (parent_rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_tpr_state CHECK (state IN ('STAGING', 'PUBLISHED', 'HELD')),
  CONSTRAINT ck_tpr_held CHECK ((state = 'HELD' AND held_reason IS NOT NULL) OR (state <> 'HELD' AND held_reason IS NULL)),
  CONSTRAINT ck_tpr_counts CHECK (rev_no > 0 AND member_count >= 0 AND added_count >= 0 AND removed_count >= 0
    AND renamed_count >= 0 AND disabled_count >= 0)
);
CREATE INDEX ix_tpr_milestone ON test_plan_rev (milestone_id, rev_no);
CREATE INDEX ix_tpr_manifest ON test_plan_rev (milestone_id, manifest_sha256);

CREATE TABLE test_plan_decision (
  rev_id VARCHAR(120) NOT NULL,
  decision VARCHAR(10) NOT NULL,
  reason VARCHAR(1000) NOT NULL,
  decided_by VARCHAR(200) NOT NULL,
  decided_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_plan_decision PRIMARY KEY (rev_id),
  CONSTRAINT fk_tpd_rev FOREIGN KEY (rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_tpd_decision CHECK (decision IN ('PUBLISHED', 'ABANDONED'))
);

CREATE TABLE test_plan_head (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  head_rev_id VARCHAR(120),
  head_seq BIGINT NOT NULL,
  publish_seq BIGINT NOT NULL,
  version BIGINT NOT NULL,
  CONSTRAINT pk_test_plan_head PRIMARY KEY (project_id, milestone_id),
  CONSTRAINT fk_tph_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tph_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_tph_rev FOREIGN KEY (head_rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_tph_seq CHECK (head_seq >= 0 AND publish_seq >= head_seq AND version >= 0)
);

CREATE TABLE test_plan_member (
  rev_id VARCHAR(120) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  disabled_flag INTEGER NOT NULL,
  CONSTRAINT pk_test_plan_member PRIMARY KEY (rev_id, case_id),
  CONSTRAINT fk_tpm_rev FOREIGN KEY (rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT fk_tpm_case FOREIGN KEY (case_id) REFERENCES test_case (id),
  CONSTRAINT ck_tpm_disabled CHECK (disabled_flag IN (0, 1))
);
CREATE INDEX ix_tpm_case ON test_plan_member (case_id, rev_id);

CREATE TABLE test_plan_diff (
  rev_id VARCHAR(120) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  change_kind VARCHAR(12) NOT NULL,
  CONSTRAINT pk_test_plan_diff PRIMARY KEY (rev_id, case_id),
  CONSTRAINT fk_tpdf_rev FOREIGN KEY (rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT fk_tpdf_case FOREIGN KEY (case_id) REFERENCES test_case (id),
  CONSTRAINT ck_tpdf_kind CHECK (change_kind IN ('ADDED', 'REMOVED', 'RENAMED_FROM', 'RENAMED_TO', 'DISABLED', 'ENABLED'))
);

CREATE TABLE test_case_alias (
  project_id VARCHAR(64) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  new_case_id VARCHAR(120) NOT NULL,
  rev_id VARCHAR(120) NOT NULL,
  CONSTRAINT pk_test_case_alias PRIMARY KEY (rev_id, old_case_id),
  CONSTRAINT fk_tca_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tca_old FOREIGN KEY (old_case_id) REFERENCES test_case (id),
  CONSTRAINT fk_tca_new FOREIGN KEY (new_case_id) REFERENCES test_case (id),
  CONSTRAINT fk_tca_rev FOREIGN KEY (rev_id) REFERENCES test_plan_rev (id)
);
CREATE INDEX ix_tca_old ON test_case_alias (project_id, old_case_id);
