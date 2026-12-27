-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The selector that the application account adds (before V80).
INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, pattern_kind, pattern,
    created_by, created_at)
VALUES ('a', 'TASK', 'by-name', 2, 'a|1.0', 'INCLUDE', 'CASE', 'a-3', 'claude:a', :at);
