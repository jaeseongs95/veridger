-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V84: the authors of a project are found by an index, and a waived milestone belongs to the project of its waiver.

-- 1. The history of a project asks which sessions may be its authors, by the project alone; no index of the grants began
--    with it.
CREATE INDEX ix_session_grant_project ON session_grant (project_id, author_id);

-- 2. The waiver of a milestone named the waiver by its history row only, so it could name a milestone of another project.
ALTER TABLE test_completion_waiver ADD CONSTRAINT uq_tcwv_history_project UNIQUE (history_id, project_id);
ALTER TABLE test_waiver_milestone DROP CONSTRAINT fk_tcwvm_waiver;
ALTER TABLE test_waiver_milestone ADD CONSTRAINT fk_tcwvm_waiver
  FOREIGN KEY (history_id, project_id) REFERENCES test_completion_waiver (history_id, project_id);
