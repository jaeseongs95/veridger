-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V83: a waiver of a completion names every milestone that the completion waived, and every table that names a milestone of a
-- project names it by the project and the id.

-- 1. The milestones of each waiver. A waiver written until now holds the milestone that its counts were made in; one without a
--    milestone stands for those that hold its record now.
CREATE TABLE test_completion_waiver_milestone (
  history_id BIGINT NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  CONSTRAINT pk_test_completion_waiver_ms PRIMARY KEY (history_id, milestone_id),
  CONSTRAINT fk_tcwvm_waiver FOREIGN KEY (history_id) REFERENCES test_completion_waiver (history_id),
  CONSTRAINT fk_tcwvm_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id)
);

INSERT INTO test_completion_waiver_milestone (history_id, project_id, milestone_id)
SELECT w.history_id, w.project_id, w.milestone_id FROM test_completion_waiver w WHERE w.milestone_id IS NOT NULL;

INSERT INTO test_completion_waiver_milestone (history_id, project_id, milestone_id)
SELECT w.history_id, i.project_id, i.milestone_id FROM test_completion_waiver w
JOIN milestone_item i ON i.project_id = w.project_id AND i.item_kind = LOWER(w.target_entity) AND i.item_id = w.target_id
WHERE w.milestone_id IS NULL;

-- 2. A milestone id that may be absent stays unchecked when it is, as before.
ALTER TABLE test_completion_waiver DROP CONSTRAINT fk_tcwv_milestone;
ALTER TABLE test_completion_waiver ADD CONSTRAINT fk_tcwv_milestone
  FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id);

ALTER TABLE test_ingest DROP CONSTRAINT fk_ting_milestone;
ALTER TABLE test_ingest ADD CONSTRAINT fk_ting_milestone
  FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id);

ALTER TABLE test_ci_token DROP CONSTRAINT fk_test_ci_token_ms;
ALTER TABLE test_ci_token ADD CONSTRAINT fk_test_ci_token_ms
  FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id);

-- 3. milestone_item keeps the key that names the project too (fk_ms_item_proj_ms).
ALTER TABLE milestone_item DROP CONSTRAINT fk_ms_item_milestone;
