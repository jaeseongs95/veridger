-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A ledger with a release criterion, its link, its history and the preset that grants its permission (before V72).
INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'One', 1, 'user:owner');
INSERT INTO milestone (id, project_id, name) VALUES ('m-1', 'P1', '1.0');
INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, version, created_by)
VALUES ('P1-C-1', 'p1-c-1', 'P1', 'm-1', 'RC-01', 'it runs', 'MET', 2, 'claude:a');
INSERT INTO task (id, id_key, project_id, title, purpose, success_condition, state, version, created_at, updated_at, created_by)
VALUES ('P1-T-0001', 'p1-t-0001', 'P1', 't', 'p', 's', 'ACTIVE', 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'claude:a');
INSERT INTO criterion_link (link_key, criterion_id, task_id, created_by)
VALUES ('P1-C-1|P1-T-0001', 'P1-C-1', 'P1-T-0001', 'claude:a');
INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, reason, operation_key)
VALUES (1, CURRENT_TIMESTAMP, 'claude:a', 'ledger_author', 'DECLARED', 'CRITERION', 'P1-C-1', 'CREATE', '{}',
    'a reason that is long', 'op-1');
INSERT INTO grant_preset (preset_id, name, name_key, created_at, updated_at)
VALUES ('worker', 'Worker', 'worker', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);
INSERT INTO grant_preset_scope (preset_id, grant_scope) VALUES ('worker', 'CRITERION_CREATE');
INSERT INTO grant_preset_scope (preset_id, grant_scope) VALUES ('worker', 'TASK_CREATE');
