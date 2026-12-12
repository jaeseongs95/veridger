-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V43: attribute columns of a common code and the attributes of a project.
--
-- atrb01 .. atrb10 are values that describe a common code itself; the group of the code declares what some of them mean (the
-- program checks and reads only those), any other slot is free text of at most 200 characters. The existing codes have none.
--
-- The attributes of a project are data, not columns of project: project_attr_def defines an attribute (its type, the code group
-- of a code attribute, how many values, a default) and project_attr holds the values of each project. A new attribute is a new
-- row of project_attr_def, so it needs no change of the schema. A project without a stored value has the default of the
-- definition, so every project that exists before this file keeps test cases off.
--
-- The three system attributes are installed here; created_at is empty for a definition that the schema installs.
--
-- PROJECT_KIND is the code list of the kinds of project; its atrb01 (Y/N) suggests turning test cases on when the kind is chosen.

ALTER TABLE common_code ADD COLUMN atrb01 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb02 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb03 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb04 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb05 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb06 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb07 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb08 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb09 VARCHAR(200);
ALTER TABLE common_code ADD COLUMN atrb10 VARCHAR(200);
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_group;
ALTER TABLE common_code ADD CONSTRAINT ck_common_code_group CHECK (code_group IN ('ISSUE_CATEGORY', 'ISSUE_SEVERITY',
  'DELIVERABLE_KIND', 'RELATION_KIND', 'PROJECT_KIND'));

CREATE TABLE project_attr_def (
  attr_name VARCHAR(30) NOT NULL,
  name_ko VARCHAR(200) NOT NULL,
  name_en VARCHAR(200) NOT NULL,
  val_type VARCHAR(10) NOT NULL,
  code_group VARCHAR(20),
  multi_use INTEGER NOT NULL,
  main_use INTEGER NOT NULL,
  required_flag INTEGER NOT NULL,
  system_flag INTEGER NOT NULL,
  max_count INTEGER NOT NULL,
  default_val VARCHAR(200),
  show_when VARCHAR(30),
  sort_order INTEGER NOT NULL,
  state VARCHAR(10) NOT NULL,
  version BIGINT NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP,
  CONSTRAINT pk_project_attr_def PRIMARY KEY (attr_name),
  CONSTRAINT ck_project_attr_def_type CHECK (val_type IN ('FLAG', 'CODE', 'TEXT', 'INTEGER', 'DATE')),
  CONSTRAINT ck_project_attr_def_group CHECK ((val_type = 'CODE' AND code_group IS NOT NULL)
    OR (val_type <> 'CODE' AND code_group IS NULL)),
  CONSTRAINT ck_project_attr_def_multi CHECK (multi_use IN (0, 1) AND (multi_use = 0 OR val_type = 'CODE')),
  CONSTRAINT ck_project_attr_def_main CHECK (main_use IN (0, 1) AND (main_use = 0 OR multi_use = 1)),
  CONSTRAINT ck_project_attr_def_req CHECK (required_flag IN (0, 1)),
  CONSTRAINT ck_project_attr_def_sys CHECK (system_flag IN (0, 1)),
  CONSTRAINT ck_project_attr_def_count CHECK (max_count >= 1 AND max_count <= 50 AND (multi_use = 1 OR max_count = 1)),
  CONSTRAINT ck_project_attr_def_state CHECK (state IN ('ACTIVE', 'INACTIVE')),
  CONSTRAINT fk_project_attr_def_show FOREIGN KEY (show_when) REFERENCES project_attr_def (attr_name)
);

CREATE TABLE project_attr (
  project_id VARCHAR(64) NOT NULL,
  attr_name VARCHAR(30) NOT NULL,
  val_key VARCHAR(32) NOT NULL,
  val_group VARCHAR(20),
  val_code VARCHAR(32),
  val_text VARCHAR(1000),
  main_flag INTEGER NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_project_attr PRIMARY KEY (project_id, attr_name, val_key),
  CONSTRAINT fk_project_attr_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_project_attr_def FOREIGN KEY (attr_name) REFERENCES project_attr_def (attr_name),
  CONSTRAINT fk_project_attr_code FOREIGN KEY (val_group, val_code) REFERENCES common_code (code_group, code),
  CONSTRAINT ck_project_attr_value CHECK ((val_code IS NOT NULL AND val_group IS NOT NULL AND val_text IS NULL
    AND val_key = val_code) OR (val_code IS NULL AND val_group IS NULL AND val_text IS NOT NULL AND val_key = '-')),
  CONSTRAINT ck_project_attr_main CHECK (main_flag IN (0, 1) AND (main_flag = 0 OR val_code IS NOT NULL))
);
CREATE INDEX ix_project_attr_code ON project_attr (val_group, val_code, project_id);

INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('kind', '구분', 'Kind', 'CODE', 'PROJECT_KIND', 1, 1, 0, 1, 10, NULL, NULL, 10, 'ACTIVE', 0, 'user:owner');
INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('test_cases', '테스트 케이스 사용', 'Test cases', 'FLAG', NULL, 0, 0, 0, 1, 1, 'N', NULL, 20, 'ACTIVE', 0, 'user:owner');
INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('test_gate', '테스트 완료 차단', 'Test gate', 'FLAG', NULL, 0, 0, 0, 1, 1, 'Y', 'test_cases', 30, 'ACTIVE', 0,
  'user:owner');

INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'software', '소프트웨어', 'Software', '프로그램, 서비스, 라이브러리', 'Programs, services, libraries', 1,
  'ACTIVE', 'user:owner', 'Y');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'data', '데이터', 'Data', '데이터 수집, 분석, 모델', 'Data collection, analysis, models', 2, 'ACTIVE',
  'user:owner', 'N');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'publishing', '출판', 'Publishing', '책, 문서, 출판물', 'Books, documents, publications', 3, 'ACTIVE',
  'user:owner', 'N');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'media', '영상·미디어', 'Media', '영상, 음성, 그래픽', 'Video, audio, graphics', 4, 'ACTIVE', 'user:owner',
  'N');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'research', '연구·논문', 'Research', '연구, 논문, 보고서', 'Research, papers, reports', 5, 'ACTIVE',
  'user:owner', 'N');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'design', '디자인', 'Design', '제품, 화면, 시각 디자인', 'Product, interface, visual design', 6, 'ACTIVE',
  'user:owner', 'N');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by, atrb01)
VALUES ('PROJECT_KIND', 'other', '기타', 'Other', '그 밖의 프로젝트', 'Any other project', 9, 'ACTIVE', 'user:owner', 'N');

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE',
  'OAUTH_CLIENT_ADDED', 'OAUTH_CLIENT_EDITED', 'OAUTH_CLIENT_REVOKED', 'OAUTH_GRANT_ISSUED', 'OAUTH_GRANT_REVOKED',
  'OAUTH_KEY_RETIRED', 'OAUTH_TTL_SET', 'SIGN_IN_CHANGED', 'CRIT_LINK_RESTORED', 'CRIT_LINK_DISCARDED', 'PROJECT_ATTR_DEF'
));
