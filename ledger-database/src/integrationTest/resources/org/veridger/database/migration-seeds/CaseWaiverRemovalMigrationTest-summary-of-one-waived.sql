-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The counts of the milestone of one waived case (before V68).
INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, waived_count,
    publish_seq, version)
VALUES ('P1', 'M1', 1, 0, 0, 0, 1, 3, 7);
