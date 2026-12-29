-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V78: the code coverage of a test run: the lines and branches that its tests could run and those that they ran, of the sources of
-- one commit. The numbers are kept as they were counted. A project may set the least percentages; none is set at first.

CREATE TABLE test_run_coverage (
  run_id         VARCHAR(120) NOT NULL,
  commit_sha     VARCHAR(64)  NOT NULL,
  line_total     BIGINT       NOT NULL,
  line_covered   BIGINT       NOT NULL,
  branch_total   BIGINT       NOT NULL,
  branch_covered BIGINT       NOT NULL,
  CONSTRAINT pk_test_run_coverage PRIMARY KEY (run_id),
  CONSTRAINT fk_trcov_run FOREIGN KEY (run_id) REFERENCES test_run (id)
);

INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('coverage_line_min', '줄 커버리지 기준(%)', 'Least line coverage (%)', 'INTEGER', NULL, 0, 0, 0, 1, 1, NULL,
  'test_cases', 46, 'ACTIVE', 0, 'user:owner');
INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('coverage_branch_min', '분기 커버리지 기준(%)', 'Least branch coverage (%)', 'INTEGER', NULL, 0, 0, 0, 1, 1, NULL,
  'test_cases', 47, 'ACTIVE', 0, 'user:owner');
