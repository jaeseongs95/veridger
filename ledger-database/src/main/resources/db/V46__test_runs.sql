-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V46: test runs, their results, the state of each case and the summary of a milestone, and the waivers of single cases.
--
-- A run is bound to the head revision of the plan when it starts; run_key makes a repeated upload of the same run return the
-- same run. Shards and results are written once. test_case_state keeps the latest published outcome of a case in a
-- milestone and is only moved forward (a publication with a smaller publication sequence never overwrites it).
-- test_ms_summary is the count that readiness and the attention queue read; it is computed again at each publication.
--
-- A waiver of a case is asked by an author with a reason and approved or rejected by a reviewer; it holds for the revision
-- of the plan that was the head when it was approved.

CREATE TABLE test_run (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  run_no BIGINT NOT NULL,
  plan_rev_id VARCHAR(120) NOT NULL,
  run_key VARCHAR(128) NOT NULL,
  params_sha256 VARCHAR(64) NOT NULL,
  environment VARCHAR(500),
  source VARCHAR(10) NOT NULL,
  ci_subject VARCHAR(500),
  ci_ref VARCHAR(200),
  ci_commit VARCHAR(64),
  expected_shards INTEGER NOT NULL,
  state VARCHAR(16) NOT NULL,
  publish_seq BIGINT,
  pass_count INTEGER NOT NULL,
  fail_count INTEGER NOT NULL,
  error_count INTEGER NOT NULL,
  skip_count INTEGER NOT NULL,
  flaky_count INTEGER NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  published_at TIMESTAMP,
  version BIGINT NOT NULL,
  CONSTRAINT pk_test_run PRIMARY KEY (id),
  CONSTRAINT uq_test_run_key UNIQUE (project_id, run_key),
  CONSTRAINT uq_test_run_no UNIQUE (project_id, run_no),
  CONSTRAINT fk_trun_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_trun_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_trun_rev FOREIGN KEY (plan_rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_trun_source CHECK (source IN ('LOCAL', 'OAUTH', 'CI')),
  CONSTRAINT ck_trun_state CHECK (state IN ('OPEN', 'SEALED', 'PUBLISHED', 'FAILED_IMPORT', 'ABANDONED')),
  CONSTRAINT ck_trun_counts CHECK (run_no > 0 AND expected_shards > 0 AND pass_count >= 0
    AND fail_count >= 0 AND error_count >= 0 AND skip_count >= 0 AND flaky_count >= 0 AND version >= 0),
  CONSTRAINT ck_trun_published CHECK ((state = 'PUBLISHED' AND publish_seq IS NOT NULL AND published_at IS NOT NULL)
    OR (state <> 'PUBLISHED' AND publish_seq IS NULL AND published_at IS NULL))
);
CREATE INDEX ix_trun_milestone ON test_run (milestone_id, run_no);

CREATE TABLE test_run_shard (
  run_id VARCHAR(120) NOT NULL,
  shard_no INTEGER NOT NULL,
  payload_sha256 VARCHAR(64) NOT NULL,
  row_count INTEGER NOT NULL,
  uploaded_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_run_shard PRIMARY KEY (run_id, shard_no),
  CONSTRAINT fk_trs_run FOREIGN KEY (run_id) REFERENCES test_run (id),
  CONSTRAINT ck_trs_numbers CHECK (shard_no > 0 AND row_count >= 0)
);

CREATE TABLE test_result (
  run_id VARCHAR(120) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  shard_no INTEGER NOT NULL,
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  attempts INTEGER NOT NULL,
  duration_ms BIGINT,
  message VARCHAR(2000),
  CONSTRAINT pk_test_result PRIMARY KEY (run_id, case_id),
  CONSTRAINT fk_tres_run FOREIGN KEY (run_id) REFERENCES test_run (id),
  CONSTRAINT fk_tres_case FOREIGN KEY (case_id) REFERENCES test_case (id),
  CONSTRAINT ck_tres_outcome CHECK (outcome IN ('PASS', 'FAIL', 'ERROR', 'SKIP')),
  CONSTRAINT ck_tres_flaky CHECK (flaky_flag IN (0, 1) AND (flaky_flag = 0 OR outcome = 'PASS')),
  CONSTRAINT ck_tres_numbers CHECK (shard_no > 0 AND attempts >= 1 AND (duration_ms IS NULL OR duration_ms >= 0))
);
CREATE INDEX ix_tres_case ON test_result (case_id, run_id);

CREATE TABLE test_case_state (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  plan_rev_id VARCHAR(120) NOT NULL,
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  last_run_id VARCHAR(120) NOT NULL,
  publish_seq BIGINT NOT NULL,
  result_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case_state PRIMARY KEY (project_id, milestone_id, case_id),
  CONSTRAINT fk_tcs_case FOREIGN KEY (case_id) REFERENCES test_case (id),
  CONSTRAINT fk_tcs_run FOREIGN KEY (last_run_id) REFERENCES test_run (id),
  CONSTRAINT ck_tcs_outcome CHECK (outcome IN ('PASS', 'FAIL', 'ERROR', 'SKIP')),
  CONSTRAINT ck_tcs_flaky CHECK (flaky_flag IN (0, 1))
);
CREATE INDEX ix_tcs_milestone ON test_case_state (milestone_id, case_id);

CREATE TABLE test_ms_summary (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  head_rev_id VARCHAR(120) NOT NULL,
  member_count INTEGER NOT NULL,
  pass_count INTEGER NOT NULL,
  fail_count INTEGER NOT NULL,
  not_run_count INTEGER NOT NULL,
  waived_count INTEGER NOT NULL,
  publish_seq BIGINT NOT NULL,
  CONSTRAINT pk_test_ms_summary PRIMARY KEY (project_id, milestone_id),
  CONSTRAINT fk_tms_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT ck_tms_counts CHECK (member_count >= 0 AND pass_count >= 0 AND fail_count >= 0 AND not_run_count >= 0
    AND waived_count >= 0 AND publish_seq >= 0)
);

CREATE TABLE test_case_waiver (
  id VARCHAR(36) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  plan_rev_id VARCHAR(120) NOT NULL,
  waiver_kind VARCHAR(10) NOT NULL,
  reason VARCHAR(1000) NOT NULL,
  state VARCHAR(10) NOT NULL,
  requested_by VARCHAR(200) NOT NULL,
  requested_at TIMESTAMP NOT NULL,
  decided_by VARCHAR(200),
  decided_at TIMESTAMP,
  decide_reason VARCHAR(1000),
  version BIGINT NOT NULL,
  CONSTRAINT pk_test_case_waiver PRIMARY KEY (id),
  CONSTRAINT fk_tcw_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tcw_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_tcw_case FOREIGN KEY (case_id) REFERENCES test_case (id),
  CONSTRAINT fk_tcw_rev FOREIGN KEY (plan_rev_id) REFERENCES test_plan_rev (id),
  CONSTRAINT ck_tcw_kind CHECK (waiver_kind IN ('FAIL', 'SKIP', 'FLAKY', 'NOT_RUN')),
  CONSTRAINT ck_tcw_state CHECK (state IN ('REQUESTED', 'APPROVED', 'REJECTED', 'EXPIRED', 'WITHDRAWN')),
  CONSTRAINT ck_tcw_decided CHECK ((state = 'REQUESTED' AND decided_by IS NULL AND decided_at IS NULL)
    OR (state <> 'REQUESTED' AND decided_by IS NOT NULL AND decided_at IS NOT NULL)),
  CONSTRAINT ck_tcw_version CHECK (version >= 0)
);
CREATE INDEX ix_tcw_milestone ON test_case_waiver (milestone_id, case_id, state);
