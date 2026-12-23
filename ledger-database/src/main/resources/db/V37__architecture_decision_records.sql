-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Architecture decision records (ADRs) are a record kind alongside issues, specifications, and tasks.
-- The server issues the ID <PROJECT_CODE>-ADR-NNNN from project.next_adr_no.
-- A record starts as PROPOSED, then becomes ACCEPTED or REJECTED.
-- An ACCEPTED record can end as SUPERSEDED (by a later record in the same project, superseded_by) or DEPRECATED.
-- The text of a decided record never changes, and the application refuses edits to it.
-- Links to issues, specifications, and tasks are rows of adr_link.
-- Links to milestones are rows of milestone_item (kind adr).
-- The shared CHECK constraints below are written in full with values added by earlier files in this release.

ALTER TABLE project ADD COLUMN next_adr_no BIGINT DEFAULT 0 NOT NULL;

CREATE TABLE adr (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  adr_no BIGINT NOT NULL,
  title VARCHAR(300) NOT NULL,
  status VARCHAR(20) NOT NULL,
  context_text ${long_text},
  decision_text ${long_text},
  alternatives ${long_text},
  consequences ${long_text},
  decided_at TIMESTAMP,
  superseded_by VARCHAR(120),
  owner_actor_id VARCHAR(200),
  origin_ref ${long_text},
  version BIGINT NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_at TIMESTAMP NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  CONSTRAINT pk_adr PRIMARY KEY (id),
  CONSTRAINT uq_adr_no UNIQUE (project_id, adr_no),
  CONSTRAINT uq_adr_proj_id UNIQUE (project_id, id),
  CONSTRAINT fk_adr_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_adr_superseded FOREIGN KEY (project_id, superseded_by) REFERENCES adr (project_id, id),
  CONSTRAINT ck_adr_status CHECK (status IN ('PROPOSED', 'ACCEPTED', 'REJECTED', 'SUPERSEDED', 'DEPRECATED')),
  CONSTRAINT ck_adr_superseded CHECK ((status = 'SUPERSEDED' AND superseded_by IS NOT NULL)
    OR (status <> 'SUPERSEDED' AND superseded_by IS NULL)),
  CONSTRAINT ck_adr_superseded_self CHECK (superseded_by IS NULL OR superseded_by <> id),
  CONSTRAINT ck_adr_decided CHECK ((status = 'PROPOSED' AND decided_at IS NULL)
    OR (status <> 'PROPOSED' AND decided_at IS NOT NULL)),
  CONSTRAINT ck_adr_no CHECK (adr_no > 0)
);
CREATE INDEX ix_adr_status ON adr (project_id, status, adr_no);
CREATE INDEX ix_adr_superseded ON adr (superseded_by);

CREATE TABLE adr_link (
  link_key VARCHAR(400) NOT NULL,
  adr_id VARCHAR(120) NOT NULL,
  issue_id VARCHAR(120),
  spec_id VARCHAR(120),
  task_id VARCHAR(120),
  created_by VARCHAR(200) NOT NULL,
  CONSTRAINT pk_adr_link PRIMARY KEY (link_key),
  CONSTRAINT fk_adr_link_adr FOREIGN KEY (adr_id) REFERENCES adr (id),
  CONSTRAINT fk_adr_link_issue FOREIGN KEY (issue_id) REFERENCES issue (id),
  CONSTRAINT fk_adr_link_spec FOREIGN KEY (spec_id) REFERENCES spec (id),
  CONSTRAINT fk_adr_link_task FOREIGN KEY (task_id) REFERENCES task (id),
  CONSTRAINT ck_adr_link_target CHECK (
    (issue_id IS NOT NULL AND spec_id IS NULL AND task_id IS NULL)
    OR (issue_id IS NULL AND spec_id IS NOT NULL AND task_id IS NULL)
    OR (issue_id IS NULL AND spec_id IS NULL AND task_id IS NOT NULL))
);
CREATE INDEX ix_adr_link_adr ON adr_link (adr_id);

ALTER TABLE history DROP CONSTRAINT ck_history_entity;
ALTER TABLE history ADD CONSTRAINT ck_history_entity CHECK (entity IN ('ISSUE', 'SPEC', 'TASK', 'CRITERION',
  'DELIVERABLE', 'ISSUE_TASK', 'ISSUE_SPEC', 'SPEC_TASK', 'ISSUE_RELATION', 'CRITERION_LINK', 'ISSUE_CASE', 'MILESTONE',
  'ADR', 'ADR_LINK'));

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
ALTER TABLE session_grant ADD CONSTRAINT ck_session_grant_scope CHECK (grant_scope IN (
  'ISSUE', 'SPEC', 'TASK', 'DELIVERABLE', 'VERIFY',
  'ISSUE_CREATE', 'ISSUE_UPDATE', 'SPEC_CREATE', 'SPEC_UPDATE',
  'TASK_CREATE', 'TASK_UPDATE', 'CRITERION_CREATE', 'CRITERION_UPDATE',
  'DELIVERABLE_ADD', 'DELIVERABLE_EDIT', 'MILESTONE_CREATE', 'MILESTONE_UPDATE',
  'ADR_CREATE', 'ADR_UPDATE'
));

ALTER TABLE milestone_item DROP CONSTRAINT ck_ms_item_kind;
ALTER TABLE milestone_item ADD CONSTRAINT ck_ms_item_kind CHECK (item_kind IN ('issue', 'spec', 'task', 'adr'));

ALTER TABLE request_receipt DROP CONSTRAINT ck_receipt_operation;
ALTER TABLE request_receipt ADD CONSTRAINT ck_receipt_operation CHECK (operation IN ('SAVE', 'TRANSITION',
  'RECORD_DELIVERABLE', 'RECORD_CASE', 'LINK', 'CORRECT', 'BATCH', 'ADR_SAVE'));
