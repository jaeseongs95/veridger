-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A link of a test case to a specification (before V80).
INSERT INTO test_case_spec (project_id, case_id, spec_id, linked_by, linked_at)
VALUES ('a', :case, :spec, 'claude:b', :at);
