-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Standard OAuth 2.1 authorization server metadata, clients, single-use hashed authorization handoffs/codes,
-- refresh-token rotation families, and Ed25519 signing-key public metadata. Private keys and plaintext secrets,
-- handoffs, authorization codes, and refresh tokens never enter the database.

CREATE TABLE oauth_signing_key (
  key_id VARCHAR(32) NOT NULL,
  public_key VARCHAR(128) NOT NULL,
  key_state VARCHAR(16) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  retired_at TIMESTAMP,
  CONSTRAINT pk_oauth_signing_key PRIMARY KEY (key_id),
  CONSTRAINT ck_oauth_skey_state CHECK (key_state IN ('ACTIVE', 'VERIFY_ONLY', 'RETIRED')),
  CONSTRAINT ck_oauth_skey_retired CHECK (retired_at IS NULL OR retired_at >= created_at)
);

CREATE TABLE oauth_client (
  client_id VARCHAR(64) NOT NULL,
  secret_hash VARCHAR(64),
  client_name VARCHAR(200) NOT NULL,
  redirect_uris_json ${long_text} NOT NULL,
  reg_kind VARCHAR(16) NOT NULL,
  auth_method VARCHAR(32) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  created_by VARCHAR(300) NOT NULL,
  revoked_at TIMESTAMP,
  revoked_by VARCHAR(300),
  CONSTRAINT pk_oauth_client PRIMARY KEY (client_id),
  CONSTRAINT ck_oauth_cli_reg_kind CHECK (reg_kind IN ('DCR', 'MANUAL')),
  CONSTRAINT ck_oauth_cli_auth_method CHECK (auth_method IN ('NONE', 'CLIENT_SECRET_POST', 'CLIENT_SECRET_BASIC')),
  CONSTRAINT ck_oauth_cli_secret CHECK ((auth_method = 'NONE' AND secret_hash IS NULL) OR (auth_method <> 'NONE' AND secret_hash IS NOT NULL)),
  CONSTRAINT ck_oauth_cli_revoked CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE TABLE oauth_auth_code (
  id BIGINT NOT NULL,
  handoff_hash VARCHAR(64) NOT NULL,
  code_hash VARCHAR(64),
  client_id VARCHAR(64) NOT NULL,
  author_id VARCHAR(200) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  redirect_uri VARCHAR(2000) NOT NULL,
  client_state VARCHAR(1000),
  code_challenge VARCHAR(128) NOT NULL,
  resource_uri VARCHAR(1000) NOT NULL,
  granted_scopes VARCHAR(500) NOT NULL,
  issued_at TIMESTAMP NOT NULL,
  handoff_expires_at TIMESTAMP NOT NULL,
  handed_off_at TIMESTAMP,
  expires_at TIMESTAMP NOT NULL,
  consumed_at TIMESTAMP,
  family_id VARCHAR(36),
  CONSTRAINT pk_oauth_auth_code PRIMARY KEY (id),
  CONSTRAINT uq_oauth_acode_handoff UNIQUE (handoff_hash),
  CONSTRAINT fk_oauth_acode_client FOREIGN KEY (client_id) REFERENCES oauth_client (client_id)
);

CREATE INDEX ix_oauth_acode_code ON oauth_auth_code (code_hash);
CREATE INDEX ix_oauth_acode_exp ON oauth_auth_code (expires_at);
-- the references to a client: the cleanup of unused dynamically registered clients and the foreign key check of a delete
CREATE INDEX ix_oauth_acode_client ON oauth_auth_code (client_id);

CREATE TABLE oauth_token_family (
  family_id VARCHAR(36) NOT NULL,
  client_id VARCHAR(64) NOT NULL,
  author_id VARCHAR(200) NOT NULL,
  resource_uri VARCHAR(1000) NOT NULL,
  granted_scopes VARCHAR(500) NOT NULL,
  approved_by VARCHAR(300) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  refreshed_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  revoked_at TIMESTAMP,
  revoked_by VARCHAR(300),
  revocation_reason VARCHAR(32),
  CONSTRAINT pk_oauth_token_family PRIMARY KEY (family_id),
  CONSTRAINT fk_oauth_tfam_client FOREIGN KEY (client_id) REFERENCES oauth_client (client_id),
  CONSTRAINT ck_oauth_tfam_reason CHECK (revocation_reason IS NULL OR revocation_reason IN (
    'OWNER_REVOKED', 'CLIENT_REVOKED', 'TOKEN_REVOKED', 'REUSE_DETECTED', 'CODE_REPLAY'
  ))
);

CREATE INDEX ix_oauth_tfam_author ON oauth_token_family (author_id);
-- the families of a client: client revocation, the cleanup of unused dynamically registered clients, foreign key checks
CREATE INDEX ix_oauth_tfam_client ON oauth_token_family (client_id);
CREATE INDEX ix_oauth_tfam_rev_exp ON oauth_token_family (revoked_at, expires_at);

CREATE TABLE oauth_refresh_token (
  token_hash VARCHAR(64) NOT NULL,
  family_id VARCHAR(36) NOT NULL,
  issued_at TIMESTAMP NOT NULL,
  rotated_at TIMESTAMP,
  CONSTRAINT pk_oauth_refresh_token PRIMARY KEY (token_hash),
  CONSTRAINT fk_oauth_rtok_family FOREIGN KEY (family_id) REFERENCES oauth_token_family (family_id)
);

CREATE INDEX ix_oauth_rtok_family ON oauth_refresh_token (family_id);

ALTER TABLE id_counter DROP CONSTRAINT ck_id_counter_name;
ALTER TABLE id_counter ADD CONSTRAINT ck_id_counter_name CHECK (name IN (
  'HISTORY', 'DELIVERABLE', 'ISSUE_CASE', 'SESSION_GRANT', 'SESSION_KEY', 'SESSION_TOKEN', 'OWNER_AUDIT', 'HOST_KEY',
  'OAUTH_SIGNING_KEY', 'OAUTH_AUTH_CODE'
));
INSERT INTO id_counter (name, issued_no) VALUES ('OAUTH_SIGNING_KEY', 0);
INSERT INTO id_counter (name, issued_no) VALUES ('OAUTH_AUTH_CODE', 0);

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE',
  'OAUTH_CLIENT_ADDED', 'OAUTH_CLIENT_REVOKED', 'OAUTH_GRANT_ISSUED', 'OAUTH_GRANT_REVOKED', 'OAUTH_KEY_RETIRED',
  'SIGN_IN_CHANGED'
));
