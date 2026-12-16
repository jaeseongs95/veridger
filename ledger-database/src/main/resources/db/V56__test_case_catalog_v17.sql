-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V56: v17.0.0 project-owned test case catalog, multi-milestone linkage, TEST_CASE_KIND code group,
-- standard QA test case fields (title, purpose, preconditions, steps, expected_result, priority),
-- optional runner test_ref with portable NOT NULL test_ref_key sentinel, and removal of test_plan_* tables.
--
-- Tables rebuilt in place with ANSI copy-and-recreate require re-applying application grants
-- (ledger-cli migrate --app-account). Stage 2 Java backfill (TestCaseV17Backfill) renumbers pre-v17
-- 6-digit test case ids (where id = prior_id) to <PROJECT_CODE>-TC-<KIND_CODE>-<NNNN> and clips titles.

ALTER TABLE common_code DROP CONSTRAINT ck_common_code_group;
ALTER TABLE common_code ADD CONSTRAINT ck_common_code_group CHECK (code_group IN ('ISSUE_CATEGORY', 'ISSUE_SEVERITY',
  'DELIVERABLE_KIND', 'RELATION_KIND', 'PROJECT_KIND', 'WORK_RULE_KIND', 'RULES_ENFORCEMENT', 'TEST_CASE_KIND'));
ALTER TABLE common_code ADD CONSTRAINT ck_cc_no_tc_ms CHECK (code_group <> 'RELATION_KIND' OR code <> 'test_case_milestone');

INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'UNIT', '단위', 'Unit', '단일 클래스·함수 수준의 단위 테스트케이스', 'Unit-level test cases for single classes or functions', 1, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'INT', '통합', 'Integration', '모듈·저장소·DB 연동 통합 테스트케이스', 'Integration test cases across modules, storage, or databases', 2, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'E2E', '종단간', 'End-to-End', '전체 사용자·시스템 흐름 종단간 테스트케이스', 'End-to-end workflow test cases', 3, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'SEC', '보안', 'Security', '권한·인증·입력검증·보안 경계 테스트케이스', 'Security boundary, auth, and input validation test cases', 4, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'UI', 'UI·접근성', 'UI & Accessibility', '화면 레이아웃·반응형·접근성·브라우저 테스트케이스', 'UI layout, responsive viewport, and browser test cases', 5, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'CLI', 'CLI·설치기', 'CLI & Installer', '명령줄 도구·설치기·훅 동작 테스트케이스', 'CLI commands, installers, and hook test cases', 6, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'MIG', '마이그레이션', 'Migration', '스키마 업그레이드·이관·호환성 테스트케이스', 'Schema upgrade and data migration test cases', 7, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('TEST_CASE_KIND', 'MANUAL', '수동', 'Manual', '자동 러너 없이 수행하는 수동 QA 테스트케이스', 'Manual QA test cases executed without an automated runner', 8, 'ACTIVE', 'user:owner');

ALTER TABLE request_receipt DROP CONSTRAINT ck_receipt_operation;
ALTER TABLE request_receipt ADD CONSTRAINT ck_receipt_operation CHECK (operation IN ('SAVE', 'TRANSITION',
  'RECORD_DELIVERABLE', 'RECORD_CASE', 'LINK', 'CORRECT', 'BATCH', 'ADR_SAVE', 'RECORD_VERIFICATION',
  'TEST_CASE_SAVE', 'TEST_SYNC', 'TEST_RESULTS', 'RULE_PROPOSE', 'RULES_ACK', 'RULE_DECIDE', 'RULES_PUBLISH'));

ALTER TABLE test_selector DROP CONSTRAINT ck_tsel_kind;
ALTER TABLE test_selector ADD CONSTRAINT ck_tsel_kind CHECK (pattern_kind IN ('KEY', 'PREFIX', 'GLOB', 'TAG', 'PATH', 'KIND'));

-- Stage 1 snapshots before dropping test_plan_* and rebuilding test tables.

CREATE TABLE tc_rebuild (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  kind_code VARCHAR(32) NOT NULL,
  kind_seq BIGINT NOT NULL,
  case_no BIGINT NOT NULL,
  title VARCHAR(300) NOT NULL,
  purpose VARCHAR(2000) NOT NULL,
  preconditions VARCHAR(2000),
  steps ${long_text},
  expected_result VARCHAR(2000),
  priority VARCHAR(16),
  test_ref VARCHAR(2000),
  test_ref_hash VARCHAR(64),
  test_ref_key VARCHAR(140) NOT NULL,
  framework VARCHAR(32),
  source_path VARCHAR(1000),
  case_tags VARCHAR(1000),
  prior_id VARCHAR(120),
  state VARCHAR(10) NOT NULL,
  version BIGINT NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_by VARCHAR(200) NOT NULL,
  updated_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_tc_rebuild PRIMARY KEY (id)
);

INSERT INTO tc_rebuild (id, project_id, kind_code, kind_seq, case_no, title, purpose, preconditions, steps,
  expected_result, priority, test_ref, test_ref_hash, test_ref_key, framework, source_path, case_tags, prior_id,
  state, version, created_by, created_at, updated_by, updated_at)
SELECT id, project_id,
  CASE WHEN first_rev_id = 'MANUAL' THEN 'MANUAL' ELSE 'UNIT' END,
  case_no, case_no, id,
  COALESCE(NULLIF(TRIM(display_name), ''), case_key),
  NULL, NULL, NULL, NULL,
  case_key, key_hash, key_hash,
  framework, source_path, case_tags, id,
  state, 0, created_by, created_at, created_by, created_at
FROM test_case;

CREATE TABLE tcm_rebuild (
  project_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  disabled_flag INTEGER NOT NULL,
  linked_seq BIGINT NOT NULL,
  linked_by VARCHAR(200) NOT NULL,
  linked_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_tcm_rebuild PRIMARY KEY (project_id, case_id, milestone_id)
);

INSERT INTO tcm_rebuild (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at)
SELECT h.project_id, m.case_id, h.milestone_id, m.disabled_flag, h.head_seq, r.created_by, r.created_at
FROM test_plan_head h
JOIN test_plan_rev r ON r.id = h.head_rev_id
JOIN test_plan_member m ON m.rev_id = h.head_rev_id
WHERE h.head_rev_id IS NOT NULL;

CREATE TABLE tca_rebuild (
  project_id VARCHAR(64) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  new_case_id VARCHAR(120) NOT NULL,
  recorded_by VARCHAR(200) NOT NULL,
  recorded_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_tca_rebuild PRIMARY KEY (project_id, old_case_id)
);

INSERT INTO tca_rebuild (project_id, old_case_id, new_case_id, recorded_by, recorded_at)
SELECT a.project_id, a.old_case_id, a.new_case_id, r.created_by, r.created_at
FROM test_case_alias a
JOIN test_plan_rev r ON r.id = a.rev_id
WHERE NOT EXISTS (
  SELECT 1 FROM test_case_alias a2
  JOIN test_plan_rev r2 ON r2.id = a2.rev_id
  WHERE a2.project_id = a.project_id AND a2.old_case_id = a.old_case_id
    AND (r2.rev_no > r.rev_no OR (r2.rev_no = r.rev_no AND r2.id > r.id))
);

CREATE TABLE tsm_rebuild (
  owner_entity VARCHAR(10) NOT NULL,
  owner_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  CONSTRAINT pk_tsm_rebuild PRIMARY KEY (owner_entity, owner_id, case_id)
);

INSERT INTO tsm_rebuild (owner_entity, owner_id, case_id, project_id, milestone_id)
SELECT sm.owner_entity, sm.owner_id, sm.case_id, sm.project_id, sm.milestone_id
FROM test_scope_member sm
JOIN test_plan_head h ON h.project_id = sm.project_id AND h.milestone_id = sm.milestone_id
WHERE h.head_rev_id IS NOT NULL
  AND sm.rev_id = h.head_rev_id
  AND EXISTS (
    SELECT 1 FROM test_plan_member m WHERE m.rev_id = h.head_rev_id AND m.case_id = sm.case_id
  );

CREATE TABLE trun_rebuild (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  run_no BIGINT NOT NULL,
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
  CONSTRAINT pk_trun_rebuild PRIMARY KEY (id)
);

INSERT INTO trun_rebuild (id, project_id, milestone_id, run_no, run_key, params_sha256, environment, source,
  ci_subject, ci_ref, ci_commit, expected_shards, state, publish_seq, pass_count, fail_count, error_count,
  skip_count, flaky_count, created_by, created_at, published_at, version)
SELECT id, project_id, milestone_id, run_no, run_key, params_sha256, environment, source,
  ci_subject, ci_ref, ci_commit, expected_shards, state, publish_seq, pass_count, fail_count, error_count,
  skip_count, flaky_count, created_by, created_at, published_at, version
FROM test_run;

CREATE TABLE tcs_rebuild (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  last_run_id VARCHAR(120) NOT NULL,
  publish_seq BIGINT NOT NULL,
  result_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_tcs_rebuild PRIMARY KEY (project_id, milestone_id, case_id)
);

INSERT INTO tcs_rebuild (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, result_at)
SELECT s.project_id, s.milestone_id, s.case_id, s.outcome, s.flaky_flag, s.last_run_id, s.publish_seq, s.result_at
FROM test_case_state s
JOIN test_plan_head h ON h.project_id = s.project_id AND h.milestone_id = s.milestone_id
WHERE h.head_rev_id IS NOT NULL
  AND s.plan_rev_id = h.head_rev_id
  AND s.publish_seq > h.head_seq
  AND EXISTS (
    SELECT 1 FROM test_plan_member m WHERE m.rev_id = h.head_rev_id AND m.case_id = s.case_id
  );

CREATE TABLE tms_rebuild (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  member_count INTEGER NOT NULL,
  pass_count INTEGER NOT NULL,
  fail_count INTEGER NOT NULL,
  not_run_count INTEGER NOT NULL,
  waived_count INTEGER NOT NULL,
  publish_seq BIGINT NOT NULL,
  version BIGINT NOT NULL,
  CONSTRAINT pk_tms_rebuild PRIMARY KEY (project_id, milestone_id)
);

INSERT INTO tms_rebuild (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, waived_count,
  publish_seq, version)
SELECT m.project_id, m.id,
  COALESCE(s.member_count, 0),
  COALESCE(s.pass_count, 0),
  COALESCE(s.fail_count, 0),
  COALESCE(s.not_run_count, 0),
  COALESCE(s.waived_count, 0),
  COALESCE(h.publish_seq, COALESCE(s.publish_seq, 0)),
  COALESCE(h.version, 0)
FROM milestone m
LEFT JOIN test_ms_summary s ON s.project_id = m.project_id AND s.milestone_id = m.id
LEFT JOIN test_plan_head h ON h.project_id = m.project_id AND h.milestone_id = m.id;

CREATE TABLE tcw_rebuild (
  id VARCHAR(36) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  waiver_kind VARCHAR(10) NOT NULL,
  reason VARCHAR(1000) NOT NULL,
  state VARCHAR(10) NOT NULL,
  requested_by VARCHAR(200) NOT NULL,
  requested_at TIMESTAMP NOT NULL,
  decided_by VARCHAR(200),
  decided_at TIMESTAMP,
  decide_reason VARCHAR(1000),
  version BIGINT NOT NULL,
  CONSTRAINT pk_tcw_rebuild PRIMARY KEY (id)
);

INSERT INTO tcw_rebuild (id, project_id, milestone_id, case_id, waiver_kind, reason, state, requested_by,
  requested_at, decided_by, decided_at, decide_reason, version)
SELECT w.id, w.project_id, w.milestone_id, w.case_id, w.waiver_kind, w.reason,
  CASE
    WHEN w.state IN ('REQUESTED', 'APPROVED')
      AND (h.head_rev_id IS NULL OR w.plan_rev_id <> h.head_rev_id) THEN 'EXPIRED'
    ELSE w.state
  END,
  w.requested_by, w.requested_at,
  CASE
    WHEN w.state IN ('REQUESTED', 'APPROVED')
      AND (h.head_rev_id IS NULL OR w.plan_rev_id <> h.head_rev_id) THEN COALESCE(w.decided_by, 'user:owner')
    ELSE w.decided_by
  END,
  CASE
    WHEN w.state IN ('REQUESTED', 'APPROVED')
      AND (h.head_rev_id IS NULL OR w.plan_rev_id <> h.head_rev_id) THEN COALESCE(w.decided_at, w.requested_at)
    ELSE w.decided_at
  END,
  CASE
    WHEN w.state IN ('REQUESTED', 'APPROVED')
      AND (h.head_rev_id IS NULL OR w.plan_rev_id <> h.head_rev_id) THEN COALESCE(w.decide_reason, 'Expired on v17.0.0 upgrade')
    ELSE w.decide_reason
  END,
  w.version
FROM test_case_waiver w
LEFT JOIN test_plan_head h ON h.project_id = w.project_id AND h.milestone_id = w.milestone_id;

CREATE TABLE tcwv_rebuild (
  history_id BIGINT NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  target_entity VARCHAR(10) NOT NULL,
  target_id VARCHAR(120) NOT NULL,
  to_state VARCHAR(20) NOT NULL,
  milestone_id VARCHAR(200),
  member_count INTEGER NOT NULL,
  not_run_count INTEGER NOT NULL,
  fail_count INTEGER NOT NULL,
  error_count INTEGER NOT NULL,
  skip_count INTEGER NOT NULL,
  unstable_count INTEGER NOT NULL,
  reason ${long_text} NOT NULL,
  waived_by VARCHAR(200) NOT NULL,
  waived_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_tcwv_rebuild PRIMARY KEY (history_id)
);

INSERT INTO tcwv_rebuild (history_id, project_id, target_entity, target_id, to_state, milestone_id, member_count,
  not_run_count, fail_count, error_count, skip_count, unstable_count, reason, waived_by, waived_at)
SELECT history_id, project_id, target_entity, target_id, to_state, milestone_id, member_count,
  not_run_count, fail_count, error_count, skip_count, unstable_count, reason, waived_by, waived_at
FROM test_completion_waiver;

CREATE TABLE ting_rebuild (
  id VARCHAR(36) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200),
  run_id VARCHAR(120),
  file_sha256 VARCHAR(64) NOT NULL,
  byte_size BIGINT NOT NULL,
  file_format VARCHAR(16) NOT NULL,
  parser_version VARCHAR(20) NOT NULL,
  state VARCHAR(10) NOT NULL,
  error_line BIGINT,
  error_text VARCHAR(500),
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  purge_after TIMESTAMP NOT NULL,
  CONSTRAINT pk_ting_rebuild PRIMARY KEY (id)
);

INSERT INTO ting_rebuild (id, project_id, milestone_id, run_id, file_sha256, byte_size, file_format,
  parser_version, state, error_line, error_text, created_by, created_at, purge_after)
SELECT id, project_id, milestone_id, run_id, file_sha256, byte_size, file_format,
  parser_version, state, error_line, error_text, created_by, created_at, purge_after
FROM test_ingest;

-- Drop child FKs on kept tables referencing rebuilt tables, then drop old tables.

ALTER TABLE test_run_shard DROP CONSTRAINT fk_trs_run;
ALTER TABLE test_result DROP CONSTRAINT fk_tres_run;
ALTER TABLE test_result DROP CONSTRAINT fk_tres_case;
ALTER TABLE test_ingest_file DROP CONSTRAINT fk_tif_ingest;

DROP TABLE test_completion_waiver;
DROP TABLE test_ingest;
DROP TABLE test_case_waiver;
DROP TABLE test_ms_summary;
DROP TABLE test_case_state;
DROP TABLE test_run;
DROP TABLE test_scope_member;
DROP TABLE test_case_alias;
DROP TABLE test_plan_decision;
DROP TABLE test_plan_diff;
DROP TABLE test_plan_member;
DROP TABLE test_plan_head;
DROP TABLE test_plan_rev;
DROP TABLE test_case;

-- Recreate v17.0.0 tables in root-to-leaf order and restore data.

CREATE TABLE test_case_seq (
  project_id VARCHAR(64) NOT NULL,
  kind_code VARCHAR(32) NOT NULL,
  next_no BIGINT NOT NULL,
  CONSTRAINT pk_test_case_seq PRIMARY KEY (project_id, kind_code),
  CONSTRAINT fk_tcseq_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_tcseq_no CHECK (next_no >= 0 AND kind_code <> '')
);

CREATE TABLE test_case (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  kind_code VARCHAR(32) NOT NULL,
  kind_seq BIGINT NOT NULL,
  case_no BIGINT NOT NULL,
  title VARCHAR(300) NOT NULL,
  purpose VARCHAR(2000) NOT NULL,
  preconditions VARCHAR(2000),
  steps ${long_text},
  expected_result VARCHAR(2000),
  priority VARCHAR(16),
  test_ref VARCHAR(2000),
  test_ref_hash VARCHAR(64),
  test_ref_key VARCHAR(140) NOT NULL,
  framework VARCHAR(32),
  source_path VARCHAR(1000),
  case_tags VARCHAR(1000),
  prior_id VARCHAR(120),
  state VARCHAR(10) NOT NULL,
  version BIGINT NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_by VARCHAR(200) NOT NULL,
  updated_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case PRIMARY KEY (id),
  CONSTRAINT uq_test_case_proj_id UNIQUE (project_id, id),
  CONSTRAINT uq_test_case_kind_seq UNIQUE (project_id, kind_code, kind_seq),
  CONSTRAINT uq_test_case_no UNIQUE (project_id, case_no),
  CONSTRAINT uq_test_case_ref_key UNIQUE (project_id, test_ref_key),
  CONSTRAINT fk_test_case_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_test_case_state CHECK (state IN ('ACTIVE', 'RETIRED')),
  CONSTRAINT ck_test_case_no CHECK (case_no > 0 AND kind_seq > 0 AND version >= 0),
  CONSTRAINT ck_test_case_text CHECK (NULLIF(TRIM(kind_code), '') IS NOT NULL
    AND NULLIF(TRIM(title), '') IS NOT NULL
    AND NULLIF(TRIM(purpose), '') IS NOT NULL
    AND NULLIF(TRIM(test_ref_key), '') IS NOT NULL),
  CONSTRAINT ck_test_case_prio CHECK (priority IS NULL OR priority IN ('P1', 'P2', 'P3')),
  CONSTRAINT ck_test_case_ref CHECK ((test_ref IS NULL AND test_ref_hash IS NULL)
    OR (test_ref IS NOT NULL AND test_ref_hash IS NOT NULL))
);

INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, preconditions, steps,
  expected_result, priority, test_ref, test_ref_hash, test_ref_key, framework, source_path, case_tags, prior_id,
  state, version, created_by, created_at, updated_by, updated_at)
SELECT id, project_id, kind_code, kind_seq, case_no, title, purpose, preconditions, steps,
  expected_result, priority, test_ref, test_ref_hash, test_ref_key, framework, source_path, case_tags, prior_id,
  state, version, created_by, created_at, updated_by, updated_at
FROM tc_rebuild;
DROP TABLE tc_rebuild;

CREATE INDEX ix_test_case_proj_kind ON test_case (project_id, kind_code, kind_seq);
CREATE INDEX ix_test_case_proj_state ON test_case (project_id, state, case_no);
CREATE INDEX ix_test_case_prior ON test_case (prior_id);

INSERT INTO test_case_seq (project_id, kind_code, next_no)
SELECT tc.project_id, tc.kind_code, MAX(tc.kind_seq)
FROM test_case tc
GROUP BY tc.project_id, tc.kind_code;

CREATE TABLE test_case_milestone (
  project_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  disabled_flag INTEGER NOT NULL,
  linked_seq BIGINT NOT NULL,
  linked_by VARCHAR(200) NOT NULL,
  linked_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case_milestone PRIMARY KEY (project_id, case_id, milestone_id),
  CONSTRAINT fk_tcm_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tcm_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT ck_tcm_flags CHECK (disabled_flag IN (0, 1) AND linked_seq >= 0)
);

INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at)
SELECT project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, linked_at
FROM tcm_rebuild;
DROP TABLE tcm_rebuild;
CREATE INDEX ix_tcm_milestone ON test_case_milestone (project_id, milestone_id, case_id);

CREATE TABLE test_case_alias (
  project_id VARCHAR(64) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  new_case_id VARCHAR(120) NOT NULL,
  recorded_by VARCHAR(200) NOT NULL,
  recorded_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case_alias PRIMARY KEY (project_id, old_case_id),
  CONSTRAINT fk_tca_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tca_old FOREIGN KEY (old_case_id) REFERENCES test_case (id),
  CONSTRAINT fk_tca_new FOREIGN KEY (new_case_id) REFERENCES test_case (id)
);

INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at)
SELECT project_id, old_case_id, new_case_id, recorded_by, recorded_at
FROM tca_rebuild;
DROP TABLE tca_rebuild;
CREATE INDEX ix_tca_new ON test_case_alias (project_id, new_case_id);

CREATE TABLE test_scope_member (
  owner_entity VARCHAR(10) NOT NULL,
  owner_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  CONSTRAINT pk_test_scope_member PRIMARY KEY (owner_entity, owner_id, case_id),
  CONSTRAINT fk_tsm_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tsm_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT ck_tsm_owner CHECK (owner_entity IN ('ISSUE', 'TASK'))
);

INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id)
SELECT owner_entity, owner_id, case_id, project_id, milestone_id
FROM tsm_rebuild;
DROP TABLE tsm_rebuild;
CREATE INDEX ix_tsm_milestone ON test_scope_member (milestone_id, case_id);
CREATE INDEX ix_tsm_proj_case ON test_scope_member (project_id, case_id);

CREATE TABLE test_run (
  id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  run_no BIGINT NOT NULL,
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
  CONSTRAINT fk_trun_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT ck_trun_source CHECK (source IN ('LOCAL', 'OAUTH', 'CI')),
  CONSTRAINT ck_trun_state CHECK (state IN ('OPEN', 'SEALED', 'PUBLISHED', 'FAILED_IMPORT', 'ABANDONED')),
  CONSTRAINT ck_trun_counts CHECK (run_no > 0 AND expected_shards > 0 AND pass_count >= 0
    AND fail_count >= 0 AND error_count >= 0 AND skip_count >= 0 AND flaky_count >= 0 AND version >= 0),
  CONSTRAINT ck_trun_published CHECK ((state = 'PUBLISHED' AND publish_seq IS NOT NULL AND published_at IS NOT NULL)
    OR (state <> 'PUBLISHED' AND publish_seq IS NULL AND published_at IS NULL))
);

INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, environment, source,
  ci_subject, ci_ref, ci_commit, expected_shards, state, publish_seq, pass_count, fail_count, error_count,
  skip_count, flaky_count, created_by, created_at, published_at, version)
SELECT id, project_id, milestone_id, run_no, run_key, params_sha256, environment, source,
  ci_subject, ci_ref, ci_commit, expected_shards, state, publish_seq, pass_count, fail_count, error_count,
  skip_count, flaky_count, created_by, created_at, published_at, version
FROM trun_rebuild;
DROP TABLE trun_rebuild;
CREATE INDEX ix_trun_milestone ON test_run (milestone_id, run_no);

CREATE TABLE test_case_state (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  last_run_id VARCHAR(120) NOT NULL,
  publish_seq BIGINT NOT NULL,
  result_at TIMESTAMP NOT NULL,
  non_ci_outcome VARCHAR(5),
  non_ci_flaky_flag INTEGER,
  non_ci_run_id VARCHAR(120),
  non_ci_publish_seq BIGINT,
  non_ci_result_at TIMESTAMP,
  CONSTRAINT pk_test_case_state PRIMARY KEY (project_id, milestone_id, case_id),
  CONSTRAINT fk_tcs_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tcs_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT fk_tcs_run FOREIGN KEY (last_run_id) REFERENCES test_run (id),
  CONSTRAINT ck_tcs_outcome CHECK (outcome IN ('PASS', 'FAIL', 'ERROR', 'SKIP')),
  CONSTRAINT ck_tcs_flaky CHECK (flaky_flag IN (0, 1)),
  CONSTRAINT ck_tcs_non_ci_outcome CHECK (non_ci_outcome IS NULL OR non_ci_outcome IN ('PASS', 'FAIL', 'ERROR', 'SKIP')),
  CONSTRAINT ck_tcs_non_ci_flaky CHECK (non_ci_flaky_flag IS NULL OR non_ci_flaky_flag IN (0, 1))
);

INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq,
  result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at)
SELECT s.project_id, s.milestone_id, s.case_id, s.outcome, s.flaky_flag, s.last_run_id, s.publish_seq, s.result_at,
  CASE WHEN u.source <> 'CI' THEN s.outcome ELSE NULL END,
  CASE WHEN u.source <> 'CI' THEN s.flaky_flag ELSE NULL END,
  CASE WHEN u.source <> 'CI' THEN s.last_run_id ELSE NULL END,
  CASE WHEN u.source <> 'CI' THEN s.publish_seq ELSE NULL END,
  CASE WHEN u.source <> 'CI' THEN s.result_at ELSE NULL END
FROM tcs_rebuild s
LEFT JOIN test_run u ON u.id = s.last_run_id;
DROP TABLE tcs_rebuild;
CREATE INDEX ix_tcs_milestone ON test_case_state (milestone_id, case_id);
CREATE INDEX ix_tcs_proj_case ON test_case_state (project_id, case_id);

CREATE TABLE test_ms_summary (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  member_count INTEGER NOT NULL,
  pass_count INTEGER NOT NULL,
  fail_count INTEGER NOT NULL,
  not_run_count INTEGER NOT NULL,
  waived_count INTEGER NOT NULL,
  publish_seq BIGINT NOT NULL,
  version BIGINT NOT NULL,
  CONSTRAINT pk_test_ms_summary PRIMARY KEY (project_id, milestone_id),
  CONSTRAINT fk_tms_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT ck_tms_counts CHECK (member_count >= 0 AND pass_count >= 0 AND fail_count >= 0 AND not_run_count >= 0
    AND waived_count >= 0 AND publish_seq >= 0 AND version >= 0)
);

INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count,
  waived_count, publish_seq, version)
SELECT project_id, milestone_id, member_count, pass_count, fail_count, not_run_count,
  waived_count, publish_seq, version
FROM tms_rebuild;
DROP TABLE tms_rebuild;

CREATE TABLE test_case_waiver (
  id VARCHAR(36) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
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
  CONSTRAINT fk_tcw_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT fk_tcw_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT ck_tcw_kind CHECK (waiver_kind IN ('FAIL', 'SKIP', 'FLAKY', 'NOT_RUN')),
  CONSTRAINT ck_tcw_state CHECK (state IN ('REQUESTED', 'APPROVED', 'REJECTED', 'EXPIRED', 'WITHDRAWN')),
  CONSTRAINT ck_tcw_decided CHECK ((state = 'REQUESTED' AND decided_by IS NULL AND decided_at IS NULL)
    OR (state <> 'REQUESTED' AND decided_by IS NOT NULL AND decided_at IS NOT NULL)),
  CONSTRAINT ck_tcw_version CHECK (version >= 0)
);

INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, reason, state, requested_by,
  requested_at, decided_by, decided_at, decide_reason, version)
SELECT id, project_id, milestone_id, case_id, waiver_kind, reason, state, requested_by,
  requested_at, decided_by, decided_at, decide_reason, version
FROM tcw_rebuild;
DROP TABLE tcw_rebuild;
CREATE INDEX ix_tcw_milestone ON test_case_waiver (milestone_id, case_id, state);
CREATE INDEX ix_tcw_proj_case ON test_case_waiver (project_id, case_id);

CREATE TABLE test_completion_waiver (
  history_id BIGINT NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  target_entity VARCHAR(10) NOT NULL,
  target_id VARCHAR(120) NOT NULL,
  to_state VARCHAR(20) NOT NULL,
  milestone_id VARCHAR(200),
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
  CONSTRAINT ck_tcwv_target CHECK (target_entity IN ('ISSUE', 'TASK')),
  CONSTRAINT ck_tcwv_counts CHECK (member_count >= 0 AND not_run_count >= 0 AND fail_count >= 0 AND error_count >= 0
    AND skip_count >= 0 AND unstable_count >= 0)
);

INSERT INTO test_completion_waiver (history_id, project_id, target_entity, target_id, to_state, milestone_id,
  member_count, not_run_count, fail_count, error_count, skip_count, unstable_count, reason, waived_by, waived_at)
SELECT history_id, project_id, target_entity, target_id, to_state, milestone_id,
  member_count, not_run_count, fail_count, error_count, skip_count, unstable_count, reason, waived_by, waived_at
FROM tcwv_rebuild;
DROP TABLE tcwv_rebuild;
CREATE INDEX ix_tcwv_project ON test_completion_waiver (project_id, waived_at, history_id);
CREATE INDEX ix_tcwv_target ON test_completion_waiver (target_entity, target_id, history_id);

CREATE TABLE test_ingest (
  id VARCHAR(36) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200),
  run_id VARCHAR(120),
  file_sha256 VARCHAR(64) NOT NULL,
  byte_size BIGINT NOT NULL,
  file_format VARCHAR(16) NOT NULL,
  parser_version VARCHAR(20) NOT NULL,
  state VARCHAR(10) NOT NULL,
  error_line BIGINT,
  error_text VARCHAR(500),
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  purge_after TIMESTAMP NOT NULL,
  target_milestones VARCHAR(4000),
  unlink_missing_flag SMALLINT DEFAULT 0 NOT NULL,
  CONSTRAINT pk_test_ingest PRIMARY KEY (id),
  CONSTRAINT fk_ting_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_ting_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_ting_run FOREIGN KEY (run_id) REFERENCES test_run (id),
  CONSTRAINT ck_ting_format CHECK (file_format IN ('JUNIT_XML', 'TEST_NDJSON', 'MANIFEST_NDJSON')),
  CONSTRAINT ck_ting_state CHECK (state IN ('STAGED', 'PARSED', 'FAILED', 'PURGED')),
  CONSTRAINT ck_ting_size CHECK (byte_size >= 0 AND (error_line IS NULL OR error_line > 0)),
  CONSTRAINT ck_ting_ms CHECK (file_format = 'MANIFEST_NDJSON' OR milestone_id IS NOT NULL),
  CONSTRAINT ck_ting_unlink CHECK (unlink_missing_flag IN (0, 1))
);

INSERT INTO test_ingest (id, project_id, milestone_id, run_id, file_sha256, byte_size, file_format,
  parser_version, state, error_line, error_text, created_by, created_at, purge_after)
SELECT id, project_id, milestone_id, run_id, file_sha256, byte_size, file_format,
  parser_version, state, error_line, error_text, created_by, created_at, purge_after
FROM ting_rebuild;
DROP TABLE ting_rebuild;
CREATE INDEX ix_ting_project ON test_ingest (project_id, state, created_at);
CREATE INDEX ix_ting_purge ON test_ingest (state, purge_after);

-- Restore child FKs on kept tables.

ALTER TABLE test_run_shard ADD CONSTRAINT fk_trs_run FOREIGN KEY (run_id) REFERENCES test_run (id);
ALTER TABLE test_result ADD CONSTRAINT fk_tres_run FOREIGN KEY (run_id) REFERENCES test_run (id);
ALTER TABLE test_result ADD CONSTRAINT fk_tres_case FOREIGN KEY (case_id) REFERENCES test_case (id);
ALTER TABLE test_ingest_file ADD CONSTRAINT fk_tif_ingest FOREIGN KEY (ingest_id) REFERENCES test_ingest (id);
