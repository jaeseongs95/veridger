-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V68: a test case that did not pass is not met. The waivers of single cases, which counted such a case as met, are gone.
-- The history keeps who asked for a waiver, who decided it and why. A case that is taken out before it is met stays in sight.

-- 1. The cases that a waiver let pass count by their latest result again: passed, failed or broken as failed, the others as not
--    run. The version 0 makes the next change of the milestone count the whole row again, which also finds the unstable cases.
UPDATE test_ms_summary SET
  pass_count = pass_count + (
    SELECT COUNT(DISTINCT w.case_id) FROM test_case_waiver w
    JOIN test_case c ON c.project_id = w.project_id AND c.id = w.case_id AND c.state = 'ACTIVE'
    JOIN test_case_milestone l ON l.project_id = w.project_id AND l.milestone_id = w.milestone_id AND l.case_id = w.case_id
      AND l.disabled_flag = 0
    JOIN test_case_state s ON s.project_id = w.project_id AND s.milestone_id = w.milestone_id AND s.case_id = w.case_id
    LEFT JOIN project_attr a ON a.project_id = w.project_id AND a.attr_name = 'test_ci_gate' AND a.val_text = 'Y'
    WHERE w.project_id = test_ms_summary.project_id AND w.milestone_id = test_ms_summary.milestone_id
      AND w.state = 'APPROVED'
      AND ((a.project_id IS NOT NULL AND s.publish_seq > l.linked_seq AND s.outcome = 'PASS')
        OR (a.project_id IS NULL AND s.non_ci_publish_seq > l.linked_seq AND s.non_ci_outcome = 'PASS'))),
  fail_count = fail_count + (
    SELECT COUNT(DISTINCT w.case_id) FROM test_case_waiver w
    JOIN test_case c ON c.project_id = w.project_id AND c.id = w.case_id AND c.state = 'ACTIVE'
    JOIN test_case_milestone l ON l.project_id = w.project_id AND l.milestone_id = w.milestone_id AND l.case_id = w.case_id
      AND l.disabled_flag = 0
    JOIN test_case_state s ON s.project_id = w.project_id AND s.milestone_id = w.milestone_id AND s.case_id = w.case_id
    LEFT JOIN project_attr a ON a.project_id = w.project_id AND a.attr_name = 'test_ci_gate' AND a.val_text = 'Y'
    WHERE w.project_id = test_ms_summary.project_id AND w.milestone_id = test_ms_summary.milestone_id
      AND w.state = 'APPROVED'
      AND ((a.project_id IS NOT NULL AND s.publish_seq > l.linked_seq AND s.outcome IN ('FAIL', 'ERROR'))
        OR (a.project_id IS NULL AND s.non_ci_publish_seq > l.linked_seq AND s.non_ci_outcome IN ('FAIL', 'ERROR')))),
  version = 0
WHERE waived_count > 0;

UPDATE test_ms_summary SET not_run_count = member_count - pass_count - fail_count
WHERE waived_count > 0;

ALTER TABLE test_ms_summary DROP COLUMN waived_count;

-- 2. The scope TEST_REVIEW only decided waivers. Its grants are closed, also those that expired without being revoked; revoked
--    grants stay as they were written. The time is the one that the migrator wrote for this file.
UPDATE session_grant SET
  revoked_at = CASE WHEN granted_at > (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 68)
    THEN granted_at ELSE (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 68) END,
  active_key = 'revoked:' || CAST(id AS VARCHAR(20))
WHERE revoked_at IS NULL AND grant_scope = 'TEST_REVIEW';

DELETE FROM grant_preset_scope WHERE grant_scope = 'TEST_REVIEW';

DROP TABLE test_case_waiver;

-- 3. The cases that left the scope of open work, or the milestone itself, before they were met. The history row of the change
--    tells who took a case out, when and why. A row goes when its case comes back.
CREATE TABLE test_scope_drop (
  owner_entity VARCHAR(10) NOT NULL,
  owner_id VARCHAR(200) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  history_id BIGINT NOT NULL,
  CONSTRAINT pk_test_scope_drop PRIMARY KEY (owner_entity, owner_id, milestone_id, case_id),
  CONSTRAINT fk_tsd_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tsd_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT fk_tsd_history FOREIGN KEY (history_id) REFERENCES history (id)
);
CREATE INDEX ix_tsd_milestone ON test_scope_drop (milestone_id, case_id);
