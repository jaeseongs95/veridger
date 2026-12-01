-- SPDX-License-Identifier: AGPL-3.0-or-later

-- history.project_id denormalizes the owning project id of each history row so project-scoped history queries can use
-- direct indexes on (project_id, id) and (project_id, occurred_at, id) without per-row subquery lookups. NULL means the
-- project was not stored (a row written before this schema, an imported row whose owner could not be resolved, or a row
-- referencing a missing entity); the query layer falls back to the key/owner rules only when NULL rows exist.
-- HistoryProjectIdFill reads every guarded fill statement (project_id IS NULL) from this file for 1.x ledger imports, so
-- keep comments outside statements and keep project_id IS NULL only on the backfill UPDATE statements.
ALTER TABLE history ADD COLUMN project_id VARCHAR(64);

UPDATE history SET project_id = (SELECT i.project_id FROM issue i WHERE i.id = history.entity_id)
  WHERE entity = 'ISSUE' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT s.project_id FROM spec s WHERE s.id = history.entity_id)
  WHERE entity = 'SPEC' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT t.project_id FROM task t WHERE t.id = history.entity_id)
  WHERE entity = 'TASK' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT c.project_id FROM milestone_criterion c WHERE c.id = history.entity_id)
  WHERE entity = 'CRITERION' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT i.project_id FROM issue i WHERE i.id = history.owner_key)
  WHERE entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_SPEC', 'ISSUE_RELATION')
    AND project_id IS NULL AND owner_key IS NOT NULL;

UPDATE history SET project_id = (SELECT s.project_id FROM spec s WHERE s.id = history.owner_key)
  WHERE entity = 'SPEC_TASK' AND project_id IS NULL AND owner_key IS NOT NULL;

UPDATE history SET project_id = (SELECT c.project_id FROM milestone_criterion c WHERE c.id = history.owner_key)
  WHERE entity = 'CRITERION_LINK' AND project_id IS NULL AND owner_key IS NOT NULL;

UPDATE history SET project_id = (SELECT p.project_id FROM issue p WHERE p.id = history.owner_key)
  WHERE entity = 'DELIVERABLE' AND project_id IS NULL AND owner_key IS NOT NULL
    AND EXISTS (SELECT 1 FROM issue p WHERE p.id = history.owner_key);

UPDATE history SET project_id = (SELECT p.project_id FROM spec p WHERE p.id = history.owner_key)
  WHERE entity = 'DELIVERABLE' AND project_id IS NULL AND owner_key IS NOT NULL
    AND EXISTS (SELECT 1 FROM spec p WHERE p.id = history.owner_key);

UPDATE history SET project_id = (SELECT p.project_id FROM task p WHERE p.id = history.owner_key)
  WHERE entity = 'DELIVERABLE' AND project_id IS NULL AND owner_key IS NOT NULL
    AND EXISTS (SELECT 1 FROM task p WHERE p.id = history.owner_key);

CREATE INDEX ix_history_proj_id ON history (project_id, id);
CREATE INDEX ix_history_proj_occ ON history (project_id, occurred_at, id);
CREATE INDEX ix_history_entity_id ON history (entity_id, id);
CREATE INDEX ix_history_ent_occ ON history (entity, occurred_at, id);
CREATE INDEX ix_history_op_occ ON history (op, occurred_at, id);
CREATE INDEX ix_history_author_occ ON history (author_id, occurred_at, id);

CREATE INDEX ix_issue_created ON issue (created_at, id);
CREATE INDEX ix_issue_proj_stat_cre ON issue (project_id, status, created_at, id);
CREATE INDEX ix_issue_proj_stat_id ON issue (project_id, status, id);
CREATE INDEX ix_issue_stat_id ON issue (status, id);
CREATE INDEX ix_issue_proj_sev_stat ON issue (project_id, severity, status);
CREATE INDEX ix_issue_proj_cat_cre ON issue (project_id, category, created_at, id);
CREATE INDEX ix_issue_proj_owner ON issue (project_id, owner_actor_id, created_at, id);

CREATE INDEX ix_spec_created ON spec (created_at, id);
CREATE INDEX ix_spec_proj_stat_cre ON spec (project_id, status, created_at, id);
CREATE INDEX ix_spec_proj_stat_id ON spec (project_id, status, id);
CREATE INDEX ix_spec_stat_id ON spec (status, id);
CREATE INDEX ix_spec_proj_owner ON spec (project_id, owner_actor_id, created_at, id);

CREATE INDEX ix_task_created ON task (created_at, id);
CREATE INDEX ix_task_proj_stat_cre ON task (project_id, state, created_at, id);
CREATE INDEX ix_task_proj_stat_id ON task (project_id, state, id);
CREATE INDEX ix_task_stat_id ON task (state, id);
CREATE INDEX ix_task_proj_owner ON task (project_id, owner_actor_id, created_at, id);

CREATE INDEX ix_crit_proj_stat_id ON milestone_criterion (project_id, state, id);
CREATE INDEX ix_crit_proj_ms_id ON milestone_criterion (project_id, milestone_name, id);
CREATE INDEX ix_crit_proj_ms_stat ON milestone_criterion (project_id, milestone_name, state);

CREATE INDEX ix_deliverable_rec ON deliverable (target_entity, recorded_by, target_id);
CREATE INDEX ix_ver_item_kind_ver ON project_version_item (project_id, item_kind, version_id, item_id);
CREATE INDEX ix_grant_live_scope ON session_grant (revoked_at, grant_scope, author_id, project_id, expires_at);
CREATE INDEX ix_att_storage_key ON attachment_storage (key_id, attachment_id, seq, rev);
CREATE INDEX ix_attachment_created ON attachment (created_at, id);
CREATE INDEX ix_issue_relation_kind ON issue_relation (kind);
CREATE INDEX ix_owner_audit_actor ON owner_audit (actor, id);
