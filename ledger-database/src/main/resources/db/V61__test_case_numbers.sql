-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V61: a test case is known by its number alone, and one test method checks it.
-- 1. test_case gets the inputs, the postconditions and the environment of a case, all optional.
-- 2. test_case_test holds the test method that checks a case, one at most, as the last sync of its suite gave it. The primary
--    key keeps two suites that are synced at the same time from giving one case two methods.
-- 3. test_case_spec links a case to the specifications it checks.
-- 4. test_result_part holds the results that the method gave for one case in one run, one for each set of parameter values and
--    each environment, the gravest 200 at most. test_result.part_count is the number of all of them. It is NULL in the results
--    of earlier releases.
-- 5. A test scope selects cases by number (CASE), tag (TAG) or kind (KIND). A selector by test name (KEY, PREFIX, GLOB) or by
--    source path (PATH) reads what a case no longer carries, so all selectors of an owner that has one of those become one
--    INCLUDE selector by number for each case that is in the scope of the owner now (test_scope_member). The scope holds the
--    same cases as before. An owner whose scope is empty keeps no selector, and its scope stays empty. The selectors of an
--    owner that uses only tags and kinds are not touched. The value list of pattern_kind has its one source in the code (V58).
-- 6. The project attribute test_case_id_required turns on the refusal of a sync that holds a test without a number.
--
-- No table is rebuilt, so the application account keeps the rights it has. The three new tables (test_case_test, test_case_spec,
-- test_result_part) and the UPDATE of test_result need new grants: ledger-cli migrate --app-account applies the grant template
-- (db-templates/dml-grants.sql) after the schema files.
-- MigrationDataCheckRepository locks test_selector and test_scope_member before the first statement of this file, so no
-- selector that is written meanwhile is lost.

ALTER TABLE test_case ADD COLUMN inputs VARCHAR(4000);
ALTER TABLE test_case ADD COLUMN postconditions VARCHAR(2000);
ALTER TABLE test_case ADD COLUMN environment VARCHAR(1000);

CREATE TABLE test_case_test (
  project_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  suite VARCHAR(100) NOT NULL,
  test_name VARCHAR(2000) NOT NULL,
  framework VARCHAR(32),
  source_path VARCHAR(1000),
  disabled_flag INTEGER NOT NULL,
  synced_by VARCHAR(200) NOT NULL,
  synced_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case_test PRIMARY KEY (project_id, case_id),
  CONSTRAINT fk_tct_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT ck_tct_values CHECK (suite <> '' AND test_name <> '' AND disabled_flag IN (0, 1))
);
CREATE INDEX ix_tct_suite ON test_case_test (project_id, suite, case_id);

CREATE TABLE test_case_spec (
  project_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  spec_id VARCHAR(120) NOT NULL,
  linked_by VARCHAR(200) NOT NULL,
  linked_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_case_spec PRIMARY KEY (project_id, case_id, spec_id),
  CONSTRAINT fk_tcsp_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tcsp_spec FOREIGN KEY (spec_id) REFERENCES spec (id)
);
CREATE INDEX ix_tcsp_spec ON test_case_spec (spec_id, case_id);

ALTER TABLE test_result ADD COLUMN part_count INTEGER;
ALTER TABLE test_result ADD CONSTRAINT ck_tres_parts CHECK (part_count IS NULL OR part_count >= 1);

CREATE TABLE test_result_part (
  run_id VARCHAR(120) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  part_hash VARCHAR(64) NOT NULL,
  variant VARCHAR(100),
  part_name VARCHAR(1000),
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  duration_ms BIGINT,
  message VARCHAR(2000),
  CONSTRAINT pk_test_result_part PRIMARY KEY (run_id, case_id, part_hash),
  CONSTRAINT fk_trp_result FOREIGN KEY (run_id, case_id) REFERENCES test_result (run_id, case_id),
  CONSTRAINT ck_trp_flaky CHECK (flaky_flag IN (0, 1) AND (flaky_flag = 0 OR outcome = 'PASS')),
  CONSTRAINT ck_trp_duration CHECK (duration_ms IS NULL OR duration_ms >= 0)
);

-- The selectors by number of the owners that have a selector by name or path: one for each case of the scope, with the author and
-- the time of the first selector of the owner.
CREATE TABLE tsel_by_number (
  project_id VARCHAR(64) NOT NULL,
  owner_entity VARCHAR(10) NOT NULL,
  owner_id VARCHAR(200) NOT NULL,
  selector_no INTEGER NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_tsel_by_number PRIMARY KEY (owner_entity, owner_id, selector_no)
);

INSERT INTO tsel_by_number (project_id, owner_entity, owner_id, selector_no, milestone_id, case_id, created_by, created_at)
SELECT s.project_id, s.owner_entity, s.owner_id,
  ROW_NUMBER() OVER (PARTITION BY m.owner_entity, m.owner_id ORDER BY m.case_id),
  s.milestone_id, m.case_id, s.created_by, s.created_at
FROM test_scope_member m
JOIN test_selector s ON s.owner_entity = m.owner_entity AND s.owner_id = m.owner_id
WHERE NOT EXISTS (
    SELECT 1 FROM test_selector earlier
    WHERE earlier.owner_entity = s.owner_entity AND earlier.owner_id = s.owner_id AND earlier.selector_no < s.selector_no
  )
  AND EXISTS (
    SELECT 1 FROM test_selector named
    WHERE named.owner_entity = s.owner_entity AND named.owner_id = s.owner_id
      AND named.pattern_kind IN ('KEY', 'PREFIX', 'GLOB', 'PATH')
  );

DELETE FROM test_selector
WHERE EXISTS (
  SELECT 1 FROM test_selector named
  WHERE named.owner_entity = test_selector.owner_entity AND named.owner_id = test_selector.owner_id
    AND named.pattern_kind IN ('KEY', 'PREFIX', 'GLOB', 'PATH')
);

INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, pattern_kind, pattern,
  created_by, created_at)
SELECT project_id, owner_entity, owner_id, selector_no, milestone_id, 'INCLUDE', 'CASE', case_id, created_by, created_at
FROM tsel_by_number;

DROP TABLE tsel_by_number;

INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('test_case_id_required', '번호 없는 시험 거부', 'Refuse tests without a number', 'FLAG', NULL, 0, 0, 0, 1, 1, 'N',
  'test_cases', 45, 'ACTIVE', 0, 'user:owner');
