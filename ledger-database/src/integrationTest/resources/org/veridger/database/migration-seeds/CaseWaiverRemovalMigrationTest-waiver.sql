-- SPDX-License-Identifier: AGPL-3.0-or-later

-- An approved waiver of a failed case (before V68).
INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, reason, state, requested_by, requested_at,
    decided_by, decided_at, decide_reason, version)
VALUES (:id, 'P1', 'M1', :id, 'FAIL', 'known', 'APPROVED', 'claude:a', :at, 'claude:r', :at, 'ok', 1);
