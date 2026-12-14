-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V49: the waivers of the test gate.
--
-- An issue resolved or a task completed with tests_waived_reason, in a project whose test gate is on, keeps the reason with
-- the counts of the cases that were not met and the revision of the plan they were counted against; the row is keyed by the
-- history row of the completion, like a waiver of a verification record. The rows are written once.

CREATE TABLE test_completion_waiver (
  history_id BIGINT NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  target_entity VARCHAR(10) NOT NULL,
  target_id VARCHAR(120) NOT NULL,
  to_state VARCHAR(20) NOT NULL,
  milestone_id VARCHAR(200),
  plan_rev_id VARCHAR(120),
  member_count INTEGER NOT NULL,
  not_run_count INTEGER NOT NULL,
  fail_count INTEGER NOT NULL,
  error_count INTEGER NOT NULL,
  skip_count INTEGER NOT NULL,
  unstable_count INTEGER NOT NULL,
  reason ${long_text} NOT NULL,
  waived_by VARCHAR(200) NOT NULL,
  waived_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_completion_waiver PRIMARY KEY (history_id),
  CONSTRAINT fk_tcwv_history FOREIGN KEY (history_id) REFERENCES history (id),
  CONSTRAINT fk_tcwv_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tcwv_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_tcwv_rev FOREIGN KEY (plan_rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_tcwv_target CHECK (target_entity IN ('ISSUE', 'TASK')),
  CONSTRAINT ck_tcwv_counts CHECK (member_count >= 0 AND not_run_count >= 0 AND fail_count >= 0 AND error_count >= 0
    AND skip_count >= 0 AND unstable_count >= 0)
);
CREATE INDEX ix_tcwv_project ON test_completion_waiver (project_id, waived_at, history_id);
CREATE INDEX ix_tcwv_target ON test_completion_waiver (target_entity, target_id, history_id);
