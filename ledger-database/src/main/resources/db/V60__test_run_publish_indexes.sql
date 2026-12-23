-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V60: partial indexes on test_run ordered by publish_seq DESC for bounded per-case flaky window lookups.
-- Without these indexes, flakyInWindow gathers and sorts every published result of each requested case since linked_seq.
-- That can spill to disk at large run counts.
-- With these indexes, it walks the newest published runs first and probes pk_test_result until the window size is reached.

CREATE INDEX ix_trun_proj_ms_pub ON test_run (project_id, milestone_id, publish_seq DESC)
  INCLUDE (id)
  WHERE state = 'PUBLISHED';

CREATE INDEX ix_trun_proj_ms_pub_nonci ON test_run (project_id, milestone_id, publish_seq DESC)
  INCLUDE (id)
  WHERE state = 'PUBLISHED' AND source <> 'CI';
