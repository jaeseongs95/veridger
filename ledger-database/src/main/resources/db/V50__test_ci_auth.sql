-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V50: CI upload tokens, vendor-neutral OIDC trust policies, OIDC jti replay store, short-lived OIDC exchange tokens,
-- the project attribute test_ci_gate (default N), and CI audit operations.

CREATE TABLE test_ci_token (
  id VARCHAR(40) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200),
  label VARCHAR(120) NOT NULL,
  token_prefix VARCHAR(16) NOT NULL,
  token_hash VARCHAR(64) NOT NULL,
  allowed_scope VARCHAR(20) NOT NULL,
  created_by VARCHAR(300) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  last_used_at TIMESTAMP,
  revoked_at TIMESTAMP,
  revoked_by VARCHAR(300),
  CONSTRAINT pk_test_ci_token PRIMARY KEY (id),
  CONSTRAINT uq_test_ci_token_hash UNIQUE (token_hash),
  CONSTRAINT fk_test_ci_token_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_test_ci_token_ms FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT ck_test_ci_token_scope CHECK (allowed_scope = 'TEST_UPLOAD'),
  CONSTRAINT ck_test_ci_token_exp CHECK (expires_at > created_at),
  CONSTRAINT ck_test_ci_token_revoked CHECK ((revoked_at IS NULL AND revoked_by IS NULL)
    OR (revoked_at IS NOT NULL AND revoked_by IS NOT NULL))
);
CREATE INDEX ix_test_ci_token_proj ON test_ci_token (project_id, created_at, id);
CREATE INDEX ix_test_ci_token_exp ON test_ci_token (expires_at);

CREATE TABLE test_oidc_trust (
  id VARCHAR(40) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  label VARCHAR(120) NOT NULL,
  issuer VARCHAR(500) NOT NULL,
  audience VARCHAR(300) NOT NULL,
  subject_pattern VARCHAR(500) NOT NULL,
  claim_rules_json ${long_text} NOT NULL,
  allow_sync INTEGER NOT NULL,
  allow_private_jwks INTEGER NOT NULL,
  ref_claim VARCHAR(120),
  commit_claim VARCHAR(120),
  state VARCHAR(12) NOT NULL,
  version BIGINT NOT NULL,
  created_by VARCHAR(300) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_by VARCHAR(300) NOT NULL,
  updated_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_oidc_trust PRIMARY KEY (id),
  CONSTRAINT fk_test_oidc_trust_proj FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_test_oidc_trust_sync CHECK (allow_sync IN (0, 1)),
  CONSTRAINT ck_test_oidc_trust_priv CHECK (allow_private_jwks IN (0, 1)),
  CONSTRAINT ck_test_oidc_trust_state CHECK (state IN ('ACTIVE', 'PAUSED', 'REVOKED')),
  CONSTRAINT ck_test_oidc_trust_ver CHECK (version >= 0)
);
CREATE INDEX ix_test_oidc_trust_proj ON test_oidc_trust (project_id, state, id);
CREATE INDEX ix_test_oidc_trust_iss ON test_oidc_trust (issuer, state);

CREATE TABLE test_oidc_jti (
  trust_id VARCHAR(40) NOT NULL,
  jti_hash VARCHAR(64) NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_oidc_jti PRIMARY KEY (trust_id, jti_hash),
  CONSTRAINT fk_test_oidc_jti_trust FOREIGN KEY (trust_id) REFERENCES test_oidc_trust (id)
);
CREATE INDEX ix_test_oidc_jti_exp ON test_oidc_jti (expires_at);

CREATE TABLE test_ci_exchange (
  id VARCHAR(40) NOT NULL,
  trust_id VARCHAR(40) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  token_hash VARCHAR(64) NOT NULL,
  allowed_scopes VARCHAR(40) NOT NULL,
  ci_subject VARCHAR(500) NOT NULL,
  ci_ref VARCHAR(200),
  ci_commit VARCHAR(64),
  created_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  revoked_at TIMESTAMP,
  CONSTRAINT pk_test_ci_exchange PRIMARY KEY (id),
  CONSTRAINT uq_test_ci_exchange_hash UNIQUE (token_hash),
  CONSTRAINT fk_test_ci_exchange_trust FOREIGN KEY (trust_id) REFERENCES test_oidc_trust (id),
  CONSTRAINT fk_test_ci_exchange_proj FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT ck_test_ci_exchange_scope CHECK (allowed_scopes IN ('TEST_UPLOAD', 'TEST_UPLOAD TEST_SYNC')),
  CONSTRAINT ck_test_ci_exchange_exp CHECK (expires_at > created_at)
);
CREATE INDEX ix_test_ci_exchange_exp ON test_ci_exchange (expires_at);
CREATE INDEX ix_test_ci_exchange_trust ON test_ci_exchange (trust_id, revoked_at);

INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('test_ci_gate', 'CI 결과 게이트 반영', 'Count CI runs in test gate', 'FLAG', NULL, 0, 0, 0, 1, 1, 'N',
  'test_cases', 40, 'ACTIVE', 0, 'user:owner');

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE',
  'OAUTH_CLIENT_ADDED', 'OAUTH_CLIENT_EDITED', 'OAUTH_CLIENT_REVOKED', 'OAUTH_GRANT_ISSUED', 'OAUTH_GRANT_REVOKED',
  'OAUTH_KEY_RETIRED', 'OAUTH_TTL_SET', 'SIGN_IN_CHANGED', 'CRIT_LINK_RESTORED', 'CRIT_LINK_DISCARDED',
  'PROJECT_ATTR_DEF', 'CI_TOKEN_ISSUE', 'CI_TOKEN_REVOKE', 'OIDC_TRUST_SET'
));
