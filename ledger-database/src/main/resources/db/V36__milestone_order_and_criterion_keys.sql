-- Milestones get a sort order of their own, and a release criterion refers to its milestone by the milestone id only.
-- 1) milestone.sort_order: unique in a project. This file gives every existing milestone a distinct value of zero or below;
--    ledger-cli migrate then numbers each project 1..n from the evidence of the ledger (a value of zero or below marks a
--    project that is not numbered yet). The application gives a new milestone the largest value of its project plus one.
-- 2) The history knows the milestone as a kind of entry (creation, edit and move of a milestone).
-- 3) milestone_criterion keeps no copy of the milestone name: the table is made again under the same name, with the
--    milestone id required and the code unique per milestone id. The application account needs its grants on the new
--    table again (ledger-cli migrate --app-account).

ALTER TABLE milestone ADD COLUMN sort_order BIGINT DEFAULT 0 NOT NULL;
CREATE TABLE ms_sort_fill (
  project_id VARCHAR(64) NOT NULL,
  id VARCHAR(200) NOT NULL,
  rank_no BIGINT NOT NULL,
  CONSTRAINT pk_ms_sort_fill PRIMARY KEY (project_id, id)
);
INSERT INTO ms_sort_fill (project_id, id, rank_no)
SELECT m.project_id, m.id,
       (SELECT COUNT(*) FROM milestone m2 WHERE m2.project_id = m.project_id AND m2.id <= m.id)
FROM milestone m;
UPDATE milestone SET sort_order = 0 - (
  SELECT f.rank_no FROM ms_sort_fill f WHERE f.project_id = milestone.project_id AND f.id = milestone.id);
DROP TABLE ms_sort_fill;
ALTER TABLE milestone ADD CONSTRAINT uq_milestone_sort UNIQUE (project_id, sort_order);

ALTER TABLE history DROP CONSTRAINT ck_history_entity;
ALTER TABLE history ADD CONSTRAINT ck_history_entity CHECK (entity IN ('ISSUE', 'SPEC', 'TASK', 'CRITERION',
  'DELIVERABLE', 'ISSUE_TASK', 'ISSUE_SPEC', 'SPEC_TASK', 'ISSUE_RELATION', 'CRITERION_LINK', 'ISSUE_CASE', 'MILESTONE'));

CREATE TABLE crit_rebuild (
  id VARCHAR(120) NOT NULL,
  id_key VARCHAR(360) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  goal_label VARCHAR(200),
  code VARCHAR(200) NOT NULL,
  criterion_text ${long_text},
  state VARCHAR(20) NOT NULL,
  version BIGINT NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  CONSTRAINT pk_crit_rebuild PRIMARY KEY (id)
);
INSERT INTO crit_rebuild (id, id_key, project_id, milestone_id, goal_label, code, criterion_text, state, version,
  created_by)
SELECT id, id_key, project_id, milestone_id, goal_label, code, criterion_text, state, version, created_by
FROM milestone_criterion;
ALTER TABLE criterion_link DROP CONSTRAINT fk_criterion_link_crit;
DROP TABLE milestone_criterion;
CREATE TABLE milestone_criterion (
  id VARCHAR(120) NOT NULL,
  id_key VARCHAR(360) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  goal_label VARCHAR(200),
  code VARCHAR(200) NOT NULL,
  criterion_text ${long_text},
  state VARCHAR(20) NOT NULL,
  version BIGINT NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  CONSTRAINT pk_milestone_criterion PRIMARY KEY (id),
  CONSTRAINT uq_criterion_id_key UNIQUE (id_key),
  CONSTRAINT fk_criterion_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_crit_proj_ms FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT uq_criterion_code UNIQUE (project_id, milestone_id, code),
  CONSTRAINT ck_criterion_state CHECK (state IN ('UNKNOWN', 'PLANNED', 'ACTIVE', 'COMPLETED', 'MET', 'NOT_MET'))
);
INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, goal_label, code, criterion_text, state, version,
  created_by)
SELECT id, id_key, project_id, milestone_id, goal_label, code, criterion_text, state, version, created_by
FROM crit_rebuild;
DROP TABLE crit_rebuild;
ALTER TABLE criterion_link ADD CONSTRAINT fk_criterion_link_crit FOREIGN KEY (criterion_id)
  REFERENCES milestone_criterion (id);
CREATE INDEX ix_criterion_state ON milestone_criterion (project_id, state);
CREATE INDEX ix_criterion_page ON milestone_criterion (project_id, id);
CREATE INDEX ix_crit_proj_stat_id ON milestone_criterion (project_id, state, id);
CREATE INDEX ix_crit_proj_msid_id ON milestone_criterion (project_id, milestone_id, id);
CREATE INDEX ix_crit_proj_msid_stat ON milestone_criterion (project_id, milestone_id, state);
