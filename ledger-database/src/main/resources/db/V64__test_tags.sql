-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V64: the tags of the test cases are records of the project.
-- 1. test_tag holds the tags that the test cases of a project can carry: a code that never changes, a name that people read and a
--    state. A retired tag stays where it is and is given to no other case. The value list of state has its one source in the code.
-- 2. test_case_tag holds the tags of each case. It replaces test_case.case_tags, which joined their names in one text, so the cases
--    of a tag are read from an index and the number and the length of the tags of a case have no limit of the column.
-- 3. A TAG selector of a test scope (test_selector.pattern) holds the code of its tag instead of its name.
--
-- TestTagFillRepository moves the tags in the same transaction: it reads the names before the first statement of this file and
-- writes the tags, the links and the patterns after the last one, as a statement of ANSI SQL cannot split a text into rows. Each
-- scope selects the same cases as before. MigrationDataCheckRepository locks test_case and test_selector before that, so no tag
-- that is written meanwhile is lost, and refuses a tag that is longer than a name can be.
--
-- No table is rebuilt, so the application account keeps the rights it has. The new tables need new grants: ledger-cli migrate
-- --app-account applies the grant template (db-templates/dml-grants.sql) after the schema files.

CREATE TABLE test_tag (
  project_id VARCHAR(64)  NOT NULL,
  tag_code   VARCHAR(32)  NOT NULL,
  name       VARCHAR(200) NOT NULL,
  state      VARCHAR(10)  NOT NULL,
  version    BIGINT       NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP    NOT NULL,
  CONSTRAINT pk_test_tag PRIMARY KEY (project_id, tag_code),
  CONSTRAINT uq_test_tag_name UNIQUE (project_id, name),
  CONSTRAINT fk_ttag_project FOREIGN KEY (project_id) REFERENCES project (id)
);

CREATE TABLE test_case_tag (
  project_id VARCHAR(64)  NOT NULL,
  case_id    VARCHAR(120) NOT NULL,
  tag_code   VARCHAR(32)  NOT NULL,
  CONSTRAINT pk_test_case_tag PRIMARY KEY (project_id, case_id, tag_code),
  CONSTRAINT fk_tctg_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tctg_tag FOREIGN KEY (project_id, tag_code) REFERENCES test_tag (project_id, tag_code)
);
CREATE INDEX ix_tctg_tag ON test_case_tag (project_id, tag_code, case_id);

ALTER TABLE test_case DROP COLUMN case_tags;
