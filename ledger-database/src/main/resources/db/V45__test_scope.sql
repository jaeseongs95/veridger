-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V45: the test scope of an issue, a task or a milestone.
--
-- A selector of an issue or a task picks cases of the plan of a milestone by key (exact), key prefix, glob (* and ? only, no regular expression),
-- engine tag or source path prefix; INCLUDE selectors apply before EXCLUDE selectors. The plan of a milestone is the scope of
-- the milestone itself, and the scope of an issue or a task is always a part of the plan of its milestone.
--
-- test_scope_member is the membership that the selectors give against the head revision of the plan. It is computed again
-- when a selector changes or a new revision is published, so it is the one table of the test scope that is rewritten.

CREATE TABLE test_selector (
  project_id VARCHAR(64) NOT NULL,
  owner_entity VARCHAR(10) NOT NULL,
  owner_id VARCHAR(200) NOT NULL,
  selector_no INTEGER NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  sel_mode VARCHAR(10) NOT NULL,
  pattern_kind VARCHAR(10) NOT NULL,
  pattern VARCHAR(1000) NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_selector PRIMARY KEY (owner_entity, owner_id, selector_no),
  CONSTRAINT fk_tsel_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tsel_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT ck_tsel_owner CHECK (owner_entity IN ('ISSUE', 'TASK')),
  CONSTRAINT ck_tsel_mode CHECK (sel_mode IN ('INCLUDE', 'EXCLUDE')),
  CONSTRAINT ck_tsel_kind CHECK (pattern_kind IN ('KEY', 'PREFIX', 'GLOB', 'TAG', 'PATH')),
  CONSTRAINT ck_tsel_no CHECK (selector_no > 0)
);
CREATE INDEX ix_tsel_milestone ON test_selector (milestone_id, owner_entity, owner_id);

CREATE TABLE test_scope_member (
  owner_entity VARCHAR(10) NOT NULL,
  owner_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  rev_id VARCHAR(120) NOT NULL,
  CONSTRAINT pk_test_scope_member PRIMARY KEY (owner_entity, owner_id, case_id),
  CONSTRAINT fk_tsm_case FOREIGN KEY (case_id) REFERENCES test_case (id),
  CONSTRAINT fk_tsm_rev FOREIGN KEY (rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_tsm_owner CHECK (owner_entity IN ('ISSUE', 'TASK'))
);
CREATE INDEX ix_tsm_milestone ON test_scope_member (milestone_id, case_id);
