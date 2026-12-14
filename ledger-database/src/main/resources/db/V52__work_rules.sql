-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V52: project work rules (rule sets, immutable rule versions and revisions, project heads,
-- drafts, proposals, acknowledgements, completion rule-gate waivers, violation links, and
-- verification item rule references).

CREATE TABLE work_rule_lock (
  lock_id INTEGER NOT NULL,
  n BIGINT NOT NULL,
  CONSTRAINT pk_work_rule_lock PRIMARY KEY (lock_id),
  CONSTRAINT ck_work_rule_lock_id CHECK (lock_id = 1)
);
INSERT INTO work_rule_lock (lock_id, n) VALUES (1, 0);

CREATE TABLE code_namespace (
  code VARCHAR(32) NOT NULL,
  kind VARCHAR(10) NOT NULL,
  CONSTRAINT pk_code_namespace PRIMARY KEY (code),
  CONSTRAINT ck_code_namespace_kind CHECK (kind IN ('PROJECT', 'SHARED'))
);

CREATE TABLE work_rule_set (
  set_code VARCHAR(32) NOT NULL,
  kind VARCHAR(10) NOT NULL,
  project_id VARCHAR(64),
  name VARCHAR(100) NOT NULL,
  all_projects INTEGER NOT NULL,
  next_rule_no BIGINT NOT NULL,
  next_proposal_no BIGINT NOT NULL,
  draft_rev BIGINT NOT NULL,
  state VARCHAR(10) NOT NULL,
  version BIGINT NOT NULL,
  CONSTRAINT pk_work_rule_set PRIMARY KEY (set_code),
  CONSTRAINT fk_wrs_namespace FOREIGN KEY (set_code) REFERENCES code_namespace (code),
  CONSTRAINT fk_wrs_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_wrs_kind CHECK (
    (kind = 'PROJECT' AND project_id IS NOT NULL AND all_projects = 0 AND state = 'ACTIVE')
    OR (kind = 'SHARED' AND project_id IS NULL)),
  CONSTRAINT ck_wrs_all_proj CHECK (all_projects IN (0, 1)),
  CONSTRAINT ck_wrs_state CHECK (state IN ('ACTIVE', 'RETIRED')),
  CONSTRAINT ck_wrs_counters CHECK (next_rule_no >= 0 AND next_proposal_no >= 0 AND draft_rev >= 0 AND version >= 0)
);
CREATE INDEX ix_wrs_project ON work_rule_set (project_id);

CREATE TABLE work_rule_set_project (
  project_id VARCHAR(64) NOT NULL,
  set_code VARCHAR(32) NOT NULL,
  sort_order INTEGER NOT NULL,
  CONSTRAINT pk_work_rule_set_project PRIMARY KEY (project_id, set_code),
  CONSTRAINT fk_wrsp_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_wrsp_set FOREIGN KEY (set_code) REFERENCES work_rule_set (set_code)
);
CREATE INDEX ix_wrsp_set ON work_rule_set_project (set_code, project_id);

CREATE TABLE work_rule (
  rule_id VARCHAR(64) NOT NULL,
  set_code VARCHAR(32) NOT NULL,
  ver_no BIGINT NOT NULL,
  state VARCHAR(10) NOT NULL,
  version BIGINT NOT NULL,
  CONSTRAINT pk_work_rule PRIMARY KEY (rule_id),
  CONSTRAINT uq_work_rule_set UNIQUE (rule_id, set_code),
  CONSTRAINT fk_wr_set FOREIGN KEY (set_code) REFERENCES work_rule_set (set_code),
  CONSTRAINT ck_wr_ver CHECK (ver_no >= 1 AND version >= 0),
  CONSTRAINT ck_wr_state CHECK (state IN ('ACTIVE', 'RETIRED'))
);
CREATE INDEX ix_wr_set ON work_rule (set_code, rule_id);

CREATE TABLE work_rule_ver (
  rule_id VARCHAR(64) NOT NULL,
  ver_no BIGINT NOT NULL,
  level VARCHAR(10) NOT NULL,
  role VARCHAR(10) NOT NULL,
  kind_code VARCHAR(32) NOT NULL,
  adr_ref VARCHAR(64),
  source_quote ${long_text},
  overrides_rule_id VARCHAR(64),
  sort_order INTEGER NOT NULL,
  title VARCHAR(200) NOT NULL,
  body ${long_text} NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_work_rule_ver PRIMARY KEY (rule_id, ver_no),
  CONSTRAINT fk_wrv_rule FOREIGN KEY (rule_id) REFERENCES work_rule (rule_id),
  CONSTRAINT fk_wrv_overrides FOREIGN KEY (overrides_rule_id) REFERENCES work_rule (rule_id),
  CONSTRAINT ck_wrv_ver CHECK (ver_no >= 1),
  CONSTRAINT ck_wrv_level CHECK (level IN ('MUST', 'SHOULD', 'MAY')),
  CONSTRAINT ck_wrv_role CHECK (role IN ('AUTHOR', 'REVIEWER', 'ALL')),
  CONSTRAINT ck_wrv_self_ovr CHECK (overrides_rule_id IS NULL OR overrides_rule_id <> rule_id)
);

CREATE TABLE work_rule_ver_phase (
  rule_id VARCHAR(64) NOT NULL,
  ver_no BIGINT NOT NULL,
  phase VARCHAR(20) NOT NULL,
  CONSTRAINT pk_work_rule_ver_phase PRIMARY KEY (rule_id, ver_no, phase),
  CONSTRAINT fk_wrvp_ver FOREIGN KEY (rule_id, ver_no) REFERENCES work_rule_ver (rule_id, ver_no),
  CONSTRAINT ck_wrvp_phase CHECK (phase IN ('GENERAL', 'BEFORE_COMPLETE', 'BEFORE_REVIEW', 'BEFORE_RELEASE'))
);

CREATE TABLE work_rule_rev (
  set_code VARCHAR(32) NOT NULL,
  rev_no BIGINT NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  published_by VARCHAR(200) NOT NULL,
  published_at TIMESTAMP NOT NULL,
  reason ${long_text} NOT NULL,
  delegated INTEGER NOT NULL,
  CONSTRAINT pk_work_rule_rev PRIMARY KEY (set_code, rev_no),
  CONSTRAINT fk_wrr_set FOREIGN KEY (set_code) REFERENCES work_rule_set (set_code),
  CONSTRAINT ck_wrr_rev CHECK (rev_no >= 1),
  CONSTRAINT ck_wrr_delegated CHECK (delegated IN (0, 1))
);

CREATE TABLE work_rule_rev_item (
  set_code VARCHAR(32) NOT NULL,
  rev_no BIGINT NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  ver_no BIGINT NOT NULL,
  CONSTRAINT pk_work_rule_rev_item PRIMARY KEY (set_code, rev_no, rule_id),
  CONSTRAINT fk_wrri_rev FOREIGN KEY (set_code, rev_no) REFERENCES work_rule_rev (set_code, rev_no),
  CONSTRAINT fk_wrri_ver FOREIGN KEY (rule_id, ver_no) REFERENCES work_rule_ver (rule_id, ver_no)
);

CREATE TABLE project_rules_head (
  project_id VARCHAR(64) NOT NULL,
  rev_no BIGINT NOT NULL,
  sha256 VARCHAR(64),
  version BIGINT NOT NULL,
  CONSTRAINT pk_project_rules_head PRIMARY KEY (project_id),
  CONSTRAINT fk_prh_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_prh_rev CHECK ((rev_no = 0 AND sha256 IS NULL) OR (rev_no >= 1 AND sha256 IS NOT NULL)),
  CONSTRAINT ck_prh_ver CHECK (version >= 0)
);

CREATE TABLE project_rules_rev (
  project_id VARCHAR(64) NOT NULL,
  rev_no BIGINT NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_project_rules_rev PRIMARY KEY (project_id, rev_no),
  CONSTRAINT fk_prr_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_prr_rev CHECK (rev_no >= 1)
);

CREATE TABLE project_rules_rev_set (
  project_id VARCHAR(64) NOT NULL,
  rev_no BIGINT NOT NULL,
  pos INTEGER NOT NULL,
  set_code VARCHAR(32) NOT NULL,
  set_rev_no BIGINT NOT NULL,
  set_sha256 VARCHAR(64) NOT NULL,
  CONSTRAINT pk_project_rules_rev_set PRIMARY KEY (project_id, rev_no, pos),
  CONSTRAINT uq_prrs_set UNIQUE (project_id, rev_no, set_code),
  CONSTRAINT fk_prrs_proj_rev FOREIGN KEY (project_id, rev_no) REFERENCES project_rules_rev (project_id, rev_no),
  CONSTRAINT fk_prrs_set_rev FOREIGN KEY (set_code, set_rev_no) REFERENCES work_rule_rev (set_code, rev_no),
  CONSTRAINT ck_prrs_pos CHECK (pos >= 0)
);

CREATE TABLE work_rule_proposal (
  proposal_id VARCHAR(64) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  set_code VARCHAR(32) NOT NULL,
  action VARCHAR(10) NOT NULL,
  target_rule_id VARCHAR(64),
  base_ver_no BIGINT,
  level VARCHAR(10),
  role VARCHAR(10),
  kind_code VARCHAR(32),
  adr_ref VARCHAR(64),
  source_quote ${long_text},
  overrides_rule_id VARCHAR(64),
  title VARCHAR(200),
  body ${long_text},
  phases VARCHAR(100),
  reason ${long_text} NOT NULL,
  state VARCHAR(10) NOT NULL,
  proposed_by VARCHAR(200) NOT NULL,
  proposed_at TIMESTAMP NOT NULL,
  decided_by VARCHAR(200),
  decided_at TIMESTAMP,
  decision_reason ${long_text},
  version BIGINT NOT NULL,
  CONSTRAINT pk_work_rule_proposal PRIMARY KEY (proposal_id),
  CONSTRAINT fk_wrp_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_wrp_set FOREIGN KEY (set_code) REFERENCES work_rule_set (set_code),
  CONSTRAINT fk_wrp_target FOREIGN KEY (target_rule_id, set_code) REFERENCES work_rule (rule_id, set_code),
  CONSTRAINT ck_wrp_action CHECK (
    (action = 'ADD' AND target_rule_id IS NULL AND base_ver_no IS NULL)
    OR (action IN ('CHANGE', 'RETIRE') AND target_rule_id IS NOT NULL AND base_ver_no IS NOT NULL AND base_ver_no >= 1)),
  CONSTRAINT ck_wrp_state CHECK (state IN ('PENDING', 'ACCEPTED', 'REJECTED')),
  CONSTRAINT ck_wrp_level CHECK (level IS NULL OR level IN ('MUST', 'SHOULD', 'MAY')),
  CONSTRAINT ck_wrp_role CHECK (role IS NULL OR role IN ('AUTHOR', 'REVIEWER', 'ALL')),
  CONSTRAINT ck_wrp_ver CHECK (version >= 0)
);
CREATE INDEX ix_wrp_set_state ON work_rule_proposal (set_code, state, proposal_id);
CREATE INDEX ix_wrp_project ON work_rule_proposal (project_id, state, proposal_id);

CREATE TABLE work_rule_draft (
  rule_id VARCHAR(64) NOT NULL,
  set_code VARCHAR(32) NOT NULL,
  ref_rule_id VARCHAR(64),
  action VARCHAR(10) NOT NULL,
  level VARCHAR(10) NOT NULL,
  role VARCHAR(10) NOT NULL,
  kind_code VARCHAR(32) NOT NULL,
  adr_ref VARCHAR(64),
  source_quote ${long_text},
  overrides_rule_id VARCHAR(64),
  sort_order INTEGER NOT NULL,
  title VARCHAR(200) NOT NULL,
  body ${long_text} NOT NULL,
  phases VARCHAR(100) NOT NULL,
  origin_author VARCHAR(200),
  origin_proposal_id VARCHAR(64),
  version BIGINT NOT NULL,
  CONSTRAINT pk_work_rule_draft PRIMARY KEY (rule_id),
  CONSTRAINT fk_wrd_set FOREIGN KEY (set_code) REFERENCES work_rule_set (set_code),
  CONSTRAINT fk_wrd_rule FOREIGN KEY (ref_rule_id, set_code) REFERENCES work_rule (rule_id, set_code),
  CONSTRAINT fk_wrd_proposal FOREIGN KEY (origin_proposal_id) REFERENCES work_rule_proposal (proposal_id),
  CONSTRAINT ck_wrd_action CHECK (
    (action = 'ADD' AND ref_rule_id IS NULL)
    OR (action IN ('CHANGE', 'RETIRE') AND ref_rule_id IS NOT NULL AND ref_rule_id = rule_id)),
  CONSTRAINT ck_wrd_level CHECK (level IN ('MUST', 'SHOULD', 'MAY')),
  CONSTRAINT ck_wrd_role CHECK (role IN ('AUTHOR', 'REVIEWER', 'ALL')),
  CONSTRAINT ck_wrd_ver CHECK (version >= 0)
);
CREATE INDEX ix_wrd_set ON work_rule_draft (set_code, sort_order, rule_id);

CREATE TABLE work_rule_ack (
  project_id VARCHAR(64) NOT NULL,
  author_id VARCHAR(200) NOT NULL,
  rev_no BIGINT NOT NULL,
  sha256 VARCHAR(64),
  acked_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_work_rule_ack PRIMARY KEY (project_id, author_id, rev_no),
  CONSTRAINT fk_wra_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_wra_rev CHECK ((rev_no = 0 AND sha256 IS NULL) OR (rev_no >= 1 AND sha256 IS NOT NULL))
);
CREATE INDEX ix_wra_proj_author ON work_rule_ack (project_id, author_id, rev_no);

CREATE TABLE work_rule_waiver (
  history_id BIGINT NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  target_entity VARCHAR(10) NOT NULL,
  target_id VARCHAR(120) NOT NULL,
  to_state VARCHAR(20) NOT NULL,
  rules_rev BIGINT NOT NULL,
  missing_rules ${long_text} NOT NULL,
  reason ${long_text} NOT NULL,
  waived_by VARCHAR(200) NOT NULL,
  waived_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_work_rule_waiver PRIMARY KEY (history_id),
  CONSTRAINT fk_wrw_history FOREIGN KEY (history_id) REFERENCES history (id),
  CONSTRAINT fk_wrw_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_wrw_target CHECK (target_entity IN ('ISSUE', 'TASK')),
  CONSTRAINT ck_wrw_rev CHECK (rules_rev >= 1)
);
CREATE INDEX ix_wrw_project ON work_rule_waiver (project_id, waived_at, history_id);
CREATE INDEX ix_wrw_target ON work_rule_waiver (target_entity, target_id, history_id);

CREATE TABLE issue_rule_link (
  issue_id VARCHAR(120) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  created_by VARCHAR(200) NOT NULL,
  CONSTRAINT pk_issue_rule_link PRIMARY KEY (issue_id, rule_id),
  CONSTRAINT fk_irl_issue FOREIGN KEY (issue_id) REFERENCES issue (id),
  CONSTRAINT fk_irl_rule FOREIGN KEY (rule_id) REFERENCES work_rule (rule_id)
);
CREATE INDEX ix_irl_rule ON issue_rule_link (rule_id, issue_id);

ALTER TABLE verification_item ADD COLUMN rule_id VARCHAR(64);
ALTER TABLE verification_item ADD COLUMN rule_ver_no BIGINT;
ALTER TABLE verification_item ADD CONSTRAINT ck_vi_rule_pair CHECK (
  (rule_id IS NULL AND rule_ver_no IS NULL)
  OR (rule_id IS NOT NULL AND rule_ver_no IS NOT NULL AND rule_ver_no >= 1));
ALTER TABLE verification_item ADD CONSTRAINT fk_vi_rule_ver FOREIGN KEY (rule_id, rule_ver_no) REFERENCES work_rule_ver (rule_id, ver_no);

ALTER TABLE common_code DROP CONSTRAINT ck_common_code_group;
ALTER TABLE common_code ADD CONSTRAINT ck_common_code_group CHECK (code_group IN ('ISSUE_CATEGORY', 'ISSUE_SEVERITY',
  'DELIVERABLE_KIND', 'RELATION_KIND', 'PROJECT_KIND', 'WORK_RULE_KIND', 'RULES_ENFORCEMENT'));
ALTER TABLE common_code ADD CONSTRAINT ck_cc_no_issue_rule CHECK (code_group <> 'RELATION_KIND' OR code <> 'issue_rule');

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
ALTER TABLE session_grant ADD CONSTRAINT ck_session_grant_scope CHECK (grant_scope IN (
  'ISSUE', 'SPEC', 'TASK', 'DELIVERABLE', 'VERIFY',
  'ISSUE_CREATE', 'ISSUE_UPDATE', 'SPEC_CREATE', 'SPEC_UPDATE',
  'TASK_CREATE', 'TASK_UPDATE', 'CRITERION_CREATE', 'CRITERION_UPDATE',
  'DELIVERABLE_ADD', 'DELIVERABLE_EDIT', 'MILESTONE_CREATE', 'MILESTONE_UPDATE',
  'ADR_CREATE', 'ADR_UPDATE', 'VERIFICATION_REC',
  'TEST_SYNC', 'TEST_UPLOAD', 'TEST_SCOPE', 'TEST_REVIEW',
  'RULE_PROPOSE', 'RULE_PUBLISH'
));

ALTER TABLE history DROP CONSTRAINT ck_history_entity;
ALTER TABLE history ADD CONSTRAINT ck_history_entity CHECK (entity IN ('ISSUE', 'SPEC', 'TASK', 'CRITERION',
  'DELIVERABLE', 'ISSUE_TASK', 'ISSUE_SPEC', 'SPEC_TASK', 'ISSUE_RELATION', 'CRITERION_LINK', 'ISSUE_CASE', 'MILESTONE',
  'ADR', 'ADR_LINK', 'VERIFICATION', 'TEST_CASE', 'TEST_PLAN', 'TEST_RUN', 'TEST_SCOPE',
  'RULE', 'RULE_PROPOSAL', 'RULE_ACK', 'ISSUE_RULE_LINK'));

ALTER TABLE request_receipt DROP CONSTRAINT ck_receipt_operation;
ALTER TABLE request_receipt ADD CONSTRAINT ck_receipt_operation CHECK (operation IN ('SAVE', 'TRANSITION',
  'RECORD_DELIVERABLE', 'RECORD_CASE', 'LINK', 'CORRECT', 'BATCH', 'ADR_SAVE', 'RECORD_VERIFICATION',
  'TEST_SYNC', 'TEST_RESULTS', 'RULE_PROPOSE', 'RULES_ACK', 'RULE_DECIDE', 'RULES_PUBLISH'));

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE',
  'OAUTH_CLIENT_ADDED', 'OAUTH_CLIENT_EDITED', 'OAUTH_CLIENT_REVOKED', 'OAUTH_GRANT_ISSUED', 'OAUTH_GRANT_REVOKED',
  'OAUTH_KEY_RETIRED', 'OAUTH_TTL_SET', 'SIGN_IN_CHANGED', 'CRIT_LINK_RESTORED', 'CRIT_LINK_DISCARDED', 'PROJECT_ATTR_DEF',
  'CI_TOKEN_ISSUE', 'CI_TOKEN_REVOKE', 'OIDC_TRUST_SET',
  'OAUTH_SETTING_SET', 'OAUTH_KEY_ROTATE', 'OAUTH_GRANT_REV_ALL', 'OAUTH_DCR_PRUNED', 'OAUTH_CONSENT_CLEAR',
  'RULE_PUBLISH', 'RULE_SET_EDIT', 'RULE_SET_LINK', 'RULE_PROPOSAL_DECIDE', 'RULE_GATE_OVERRIDE'
));

INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'PROCESS', '프로세스', 'Process', '작업 절차와 흐름 규칙', 'Workflow and process rules', 1, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'QUALITY', '품질', 'Quality', '테스트·리뷰·코드 품질 규칙', 'Testing, review and quality rules', 2, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'SECURITY', '보안', 'Security', '보안·비밀·권한 규칙', 'Security, secret and access rules', 3, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'DOCS', '문서', 'Docs', '문서·기록·이중언어 규칙', 'Documentation and record rules', 4, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'RELEASE', '릴리즈', 'Release', '배포·버전·출시 규칙', 'Release and deployment rules', 5, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'COMMS', '소통', 'Comms', '보고·협의·협업 규칙', 'Communication and collaboration rules', 6, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('WORK_RULE_KIND', 'ENV', '환경', 'Environment', '개발·빌드·실행 환경 규칙', 'Build and runtime environment rules', 7, 'ACTIVE', 'user:owner');

INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('RULES_ENFORCEMENT', 'NONE', '없음', 'None', '규칙 확인·점검 게이트를 적용하지 않음', 'Do not enforce rule acknowledgement or checks', 1, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('RULES_ENFORCEMENT', 'ACK', '확인 필수', 'Acknowledge', '작성자 MCP 쓰기 전에 현재 규칙 판 확인을 요구함', 'Require author acknowledgement of current rules revision before writes', 2, 'ACTIVE', 'user:owner');
INSERT INTO common_code (code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state, created_by)
VALUES ('RULES_ENFORCEMENT', 'CHECK', '점검 필수', 'Check', '확인 필수에 더해 완료 전이 시 필수 BEFORE_COMPLETE 규칙의 VER 점검을 요구함', 'Require acknowledgement plus VER checks of MUST BEFORE_COMPLETE rules on completion', 3, 'ACTIVE', 'user:owner');

INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('rules_enforce', '규칙 집행', 'Rules enforcement', 'CODE', 'RULES_ENFORCEMENT', 0, 0, 0, 1, 1, 'NONE', NULL, 50,
  'ACTIVE', 0, 'user:owner');

INSERT INTO code_namespace (code, kind)
SELECT wrf_src.code, 'PROJECT'
FROM project wrf_src
WHERE NOT EXISTS (SELECT 1 FROM code_namespace cn WHERE cn.code = wrf_src.code);

INSERT INTO work_rule_set (set_code, kind, project_id, name, all_projects, next_rule_no, next_proposal_no, draft_rev, state, version)
SELECT wrf_src.code, 'PROJECT', wrf_src.id, wrf_src.code, 0, 0, 0, 0, 'ACTIVE', 0
FROM project wrf_src
WHERE NOT EXISTS (SELECT 1 FROM work_rule_set s WHERE s.set_code = wrf_src.code);

INSERT INTO project_rules_head (project_id, rev_no, sha256, version)
SELECT wrf_src.id, 0, NULL, 0
FROM project wrf_src
WHERE NOT EXISTS (SELECT 1 FROM project_rules_head h WHERE h.project_id = wrf_src.id);
