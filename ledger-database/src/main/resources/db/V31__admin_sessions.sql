-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Singleton policy controlling absolute expiration for persistent admin-web sessions (default 1440 minutes, or 1 day,
-- bounded from 15 minutes to 30 days). Also defines server-side session families with hashed, single-use rotating tokens.
CREATE TABLE admin_session_policy (
  id INTEGER NOT NULL,
  ttl_minutes INTEGER NOT NULL,
  updated_by VARCHAR(300),
  updated_at TIMESTAMP,
  CONSTRAINT pk_admin_session_policy PRIMARY KEY (id),
  CONSTRAINT ck_admin_session_policy_id CHECK (id = 1),
  CONSTRAINT ck_admin_session_policy_ttl CHECK (ttl_minutes >= 15 AND ttl_minutes <= 43200)
);

INSERT INTO admin_session_policy (id, ttl_minutes) VALUES (1, 1440);

CREATE TABLE admin_session_family (
  family_id VARCHAR(36) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  principal_name VARCHAR(300) NOT NULL,
  sign_in_method VARCHAR(16) NOT NULL,
  client_family VARCHAR(64) NOT NULL,
  client_hash VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  last_seen_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  revoked_at TIMESTAMP,
  revoked_by VARCHAR(300),
  revocation_reason VARCHAR(32),
  CONSTRAINT pk_admin_session_family PRIMARY KEY (family_id),
  CONSTRAINT ck_admin_sess_method CHECK (sign_in_method IN ('PASSKEY', 'OIDC', 'TOKEN')),
  CONSTRAINT ck_admin_sess_rev_reason CHECK (revocation_reason IS NULL OR revocation_reason IN ('LOGOUT', 'REVOKED',
    'REVOKED_ALL', 'REUSE_DETECTED', 'CLIENT_MISMATCH', 'PASSKEY_CHANGED'))
);

CREATE INDEX ix_admin_sess_fam_rev_exp ON admin_session_family (revoked_at, expires_at);

CREATE TABLE admin_session_token (
  token_hash VARCHAR(64) NOT NULL,
  family_id VARCHAR(36) NOT NULL,
  issued_at TIMESTAMP NOT NULL,
  rotated_at TIMESTAMP,
  CONSTRAINT pk_admin_session_token PRIMARY KEY (token_hash),
  CONSTRAINT fk_admin_sess_tok_fam FOREIGN KEY (family_id) REFERENCES admin_session_family (family_id)
);

CREATE INDEX ix_admin_sess_tok_fam ON admin_session_token (family_id);

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN ('GRANT_ISSUED', 'GRANT_REVOKED',
  'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'PROJECT_EDITED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'SESSION_ALIAS_SET', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT', 'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE'));
