-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Verification records: how an issue, specification, or task was checked (the method, the check items with their
-- expected and actual values, the verdict, and sealed evidence attachments). A record is never changed: a new check is a
-- new record, and a record written in error is retracted by a correction row. The completion of an issue (RESOLVED) or a
-- task (COMPLETED) needs a passing latest record or a waiver reason, unless the project turns the rule off
-- (project.verify_required, on by default, also for the projects that exist before this file).

ALTER TABLE project ADD COLUMN next_ver_no BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE project ADD COLUMN verify_required INTEGER DEFAULT 1 NOT NULL;
ALTER TABLE project ADD CONSTRAINT ck_project_verify_req CHECK (verify_required IN (0, 1));

CREATE TABLE verification (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  ver_no BIGINT NOT NULL,
  verdict VARCHAR(10) NOT NULL,
  method_summary ${long_text} NOT NULL,
  environment VARCHAR(2000),
  performed_at TIMESTAMP NOT NULL,
  recorded_at TIMESTAMP NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  CONSTRAINT pk_verification PRIMARY KEY (id),
  CONSTRAINT uq_verification_no UNIQUE (project_id, ver_no),
  CONSTRAINT fk_verification_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_verification_verdict CHECK (verdict IN ('PASS', 'FAIL')),
  CONSTRAINT ck_verification_no CHECK (ver_no > 0),
  CONSTRAINT ck_verification_time CHECK (performed_at <= recorded_at)
);
CREATE INDEX ix_verification_proj ON verification (project_id, recorded_at, id);
CREATE INDEX ix_verification_perf ON verification (project_id, performed_at, id);

CREATE TABLE verification_target (
  link_key VARCHAR(400) NOT NULL,
  verification_id VARCHAR(120) NOT NULL,
  issue_id VARCHAR(120),
  spec_id VARCHAR(120),
  task_id VARCHAR(120),
  CONSTRAINT pk_verification_target PRIMARY KEY (link_key),
  CONSTRAINT fk_vt_verification FOREIGN KEY (verification_id) REFERENCES verification (id),
  CONSTRAINT fk_vt_issue FOREIGN KEY (issue_id) REFERENCES issue (id),
  CONSTRAINT fk_vt_spec FOREIGN KEY (spec_id) REFERENCES spec (id),
  CONSTRAINT fk_vt_task FOREIGN KEY (task_id) REFERENCES task (id),
  CONSTRAINT ck_vt_target CHECK (
    (issue_id IS NOT NULL AND spec_id IS NULL AND task_id IS NULL)
    OR (issue_id IS NULL AND spec_id IS NOT NULL AND task_id IS NULL)
    OR (issue_id IS NULL AND spec_id IS NULL AND task_id IS NOT NULL))
);
CREATE INDEX ix_vt_issue ON verification_target (issue_id, verification_id);
CREATE INDEX ix_vt_spec ON verification_target (spec_id, verification_id);
CREATE INDEX ix_vt_task ON verification_target (task_id, verification_id);
CREATE INDEX ix_vt_verification ON verification_target (verification_id);

CREATE TABLE verification_item (
  verification_id VARCHAR(120) NOT NULL,
  item_no INTEGER NOT NULL,
  what_text VARCHAR(2000) NOT NULL,
  how_text ${long_text},
  expected_text ${long_text},
  actual_text ${long_text},
  outcome VARCHAR(10) NOT NULL,
  CONSTRAINT pk_verification_item PRIMARY KEY (verification_id, item_no),
  CONSTRAINT fk_vi_verification FOREIGN KEY (verification_id) REFERENCES verification (id),
  CONSTRAINT ck_vi_outcome CHECK (outcome IN ('PASS', 'FAIL', 'NA')),
  CONSTRAINT ck_vi_no CHECK (item_no > 0)
);

CREATE TABLE verification_evidence (
  verification_id VARCHAR(120) NOT NULL,
  attachment_id VARCHAR(36) NOT NULL,
  CONSTRAINT pk_verification_evid PRIMARY KEY (verification_id, attachment_id),
  CONSTRAINT fk_ve_verification FOREIGN KEY (verification_id) REFERENCES verification (id)
);
CREATE INDEX ix_ve_attachment ON verification_evidence (attachment_id);

CREATE TABLE verification_retraction (
  verification_id VARCHAR(120) NOT NULL,
  history_id BIGINT NOT NULL,
  reason ${long_text} NOT NULL,
  retracted_by VARCHAR(200) NOT NULL,
  retracted_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_verification_retr PRIMARY KEY (verification_id),
  CONSTRAINT uq_verification_retr_hist UNIQUE (history_id),
  CONSTRAINT fk_vr_verification FOREIGN KEY (verification_id) REFERENCES verification (id),
  CONSTRAINT fk_vr_history FOREIGN KEY (history_id) REFERENCES history (id)
);

CREATE TABLE verification_waiver (
  history_id BIGINT NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  target_entity VARCHAR(10) NOT NULL,
  target_id VARCHAR(120) NOT NULL,
  to_state VARCHAR(20) NOT NULL,
  reason ${long_text} NOT NULL,
  waived_by VARCHAR(200) NOT NULL,
  waived_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_verification_waiver PRIMARY KEY (history_id),
  CONSTRAINT fk_vw_history FOREIGN KEY (history_id) REFERENCES history (id),
  CONSTRAINT fk_vw_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_vw_target CHECK (target_entity IN ('ISSUE', 'SPEC', 'TASK'))
);
CREATE INDEX ix_vw_project ON verification_waiver (project_id, waived_at, history_id);
CREATE INDEX ix_vw_target ON verification_waiver (target_entity, target_id, history_id);

ALTER TABLE history DROP CONSTRAINT ck_history_entity;
ALTER TABLE history ADD CONSTRAINT ck_history_entity CHECK (entity IN ('ISSUE', 'SPEC', 'TASK', 'CRITERION',
  'DELIVERABLE', 'ISSUE_TASK', 'ISSUE_SPEC', 'SPEC_TASK', 'ISSUE_RELATION', 'CRITERION_LINK', 'ISSUE_CASE', 'MILESTONE',
  'ADR', 'ADR_LINK', 'VERIFICATION'));

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
ALTER TABLE session_grant ADD CONSTRAINT ck_session_grant_scope CHECK (grant_scope IN (
  'ISSUE', 'SPEC', 'TASK', 'DELIVERABLE', 'VERIFY',
  'ISSUE_CREATE', 'ISSUE_UPDATE', 'SPEC_CREATE', 'SPEC_UPDATE',
  'TASK_CREATE', 'TASK_UPDATE', 'CRITERION_CREATE', 'CRITERION_UPDATE',
  'DELIVERABLE_ADD', 'DELIVERABLE_EDIT', 'MILESTONE_CREATE', 'MILESTONE_UPDATE',
  'ADR_CREATE', 'ADR_UPDATE', 'VERIFICATION_REC'
));

ALTER TABLE request_receipt DROP CONSTRAINT ck_receipt_operation;
ALTER TABLE request_receipt ADD CONSTRAINT ck_receipt_operation CHECK (operation IN ('SAVE', 'TRANSITION',
  'RECORD_DELIVERABLE', 'RECORD_CASE', 'LINK', 'CORRECT', 'BATCH', 'ADR_SAVE', 'RECORD_VERIFICATION'));
