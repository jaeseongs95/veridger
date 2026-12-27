-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A test case with its tags in one text (before V64).
INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, case_tags, state, version,
    created_by, created_at, updated_by, updated_at)
VALUES (:id, :project, :kind, :no, :no, 'a title', 'a purpose', :id, :tags, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at);
