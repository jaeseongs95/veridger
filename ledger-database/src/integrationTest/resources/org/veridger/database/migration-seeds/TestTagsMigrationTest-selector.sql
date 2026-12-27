-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A selector of a test scope of a task (before V80).
INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, pattern_kind, pattern,
    created_by, created_at)
VALUES (:project, 'TASK', :task, :no, :milestone, :mode, :kind, :pattern, 'claude:a', :at);
