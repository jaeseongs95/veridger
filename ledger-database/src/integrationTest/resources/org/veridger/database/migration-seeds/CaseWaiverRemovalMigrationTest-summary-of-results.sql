-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The counts of the milestone of four cases, three of them waived (before V68).
INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, waived_count,
    publish_seq, version)
VALUES ('P1', 'M1', 4, 1, 0, 0, 3, 1, 7);
