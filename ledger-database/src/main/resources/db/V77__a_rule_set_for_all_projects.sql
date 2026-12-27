-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V77: a rule set of all projects is there from the start, so that a rule for all of them needs no set to be made and turned on first.
-- A server that has such a set keeps it and gets no second one. The code COMMON may be taken by a project or by a shared set
-- that is not for all projects; then the set is ALL_PROJECTS.
INSERT INTO code_namespace (code, kind)
SELECT 'COMMON', 'SHARED'
FROM work_rule_lock l
WHERE NOT EXISTS (SELECT 1 FROM work_rule_set s WHERE s.all_projects = 1)
  AND NOT EXISTS (SELECT 1 FROM code_namespace n WHERE n.code = 'COMMON');

INSERT INTO work_rule_set (set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, draft_rev, state, version)
SELECT n.code, n.kind, NULL, 'All projects', 1, 0, 0, 0, 'ACTIVE', 0
FROM code_namespace n
WHERE n.code = 'COMMON' AND n.kind = 'SHARED'
  AND NOT EXISTS (SELECT 1 FROM work_rule_set s WHERE s.set_code = n.code);

INSERT INTO code_namespace (code, kind)
SELECT 'ALL_PROJECTS', 'SHARED'
FROM work_rule_lock l
WHERE NOT EXISTS (SELECT 1 FROM work_rule_set s WHERE s.all_projects = 1)
  AND NOT EXISTS (SELECT 1 FROM code_namespace n WHERE n.code = 'ALL_PROJECTS');

INSERT INTO work_rule_set (set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, draft_rev, state, version)
SELECT n.code, n.kind, NULL, 'All projects', 1, 0, 0, 0, 'ACTIVE', 0
FROM code_namespace n
WHERE n.code = 'ALL_PROJECTS' AND n.kind = 'SHARED'
  AND NOT EXISTS (SELECT 1 FROM work_rule_set s WHERE s.set_code = n.code);
