-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V51: OAuth runtime settings singleton, signing key rotation requests, pending consent bindings,
-- and extended OAuth management audit operations.

CREATE TABLE oauth_setting (
  id INTEGER NOT NULL,
  op_state VARCHAR(10) NOT NULL,
  dcr_enabled INTEGER,
  dcr_max_clients INTEGER,
  prune_retention_sec INTEGER,
  dcr_redirect_hosts ${long_text},
  updated_by VARCHAR(300),
  updated_at TIMESTAMP,
  CONSTRAINT pk_oauth_setting PRIMARY KEY (id),
  CONSTRAINT ck_oauth_setting_id CHECK (id = 1),
  CONSTRAINT ck_oauth_setting_state CHECK (op_state IN ('ON', 'PAUSED', 'OFF')),
  CONSTRAINT ck_oauth_setting_dcr CHECK (dcr_enabled IS NULL OR dcr_enabled IN (0, 1)),
  CONSTRAINT ck_oauth_setting_max CHECK (dcr_max_clients IS NULL OR (dcr_max_clients >= 1 AND dcr_max_clients <= 10000)),
  CONSTRAINT ck_oauth_setting_prune CHECK (prune_retention_sec IS NULL
    OR (prune_retention_sec >= 900 AND prune_retention_sec <= 31536000))
);

INSERT INTO oauth_setting (id, op_state) VALUES (1, 'ON');

CREATE TABLE oauth_key_request (
  id VARCHAR(40) NOT NULL,
  requested_by VARCHAR(300) NOT NULL,
  requested_at TIMESTAMP NOT NULL,
  fulfilled_at TIMESTAMP,
  new_key_id VARCHAR(32),
  note VARCHAR(500),
  CONSTRAINT pk_oauth_key_request PRIMARY KEY (id),
  CONSTRAINT ck_oauth_key_req_done CHECK ((fulfilled_at IS NULL AND new_key_id IS NULL)
    OR (fulfilled_at IS NOT NULL AND new_key_id IS NOT NULL))
);
CREATE INDEX ix_oauth_key_req_time ON oauth_key_request (requested_at, id);

CREATE TABLE oauth_pending_consent (
  consent_id VARCHAR(64) NOT NULL,
  client_id VARCHAR(64) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  redirect_uri VARCHAR(2000) NOT NULL,
  client_state VARCHAR(1000),
  code_challenge VARCHAR(128) NOT NULL,
  resource_uri VARCHAR(1000) NOT NULL,
  granted_scopes VARCHAR(500) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  consumed_at TIMESTAMP,
  CONSTRAINT pk_oauth_pending_consent PRIMARY KEY (consent_id),
  CONSTRAINT fk_oauth_pend_client FOREIGN KEY (client_id) REFERENCES oauth_client (client_id),
  CONSTRAINT ck_oauth_pend_exp CHECK (expires_at > created_at)
);
CREATE INDEX ix_oauth_pend_client ON oauth_pending_consent (client_id, created_at);
CREATE INDEX ix_oauth_pend_exp ON oauth_pending_consent (expires_at);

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
  'PROJECT_ATTR_DEF', 'CI_TOKEN_ISSUE', 'CI_TOKEN_REVOKE', 'OIDC_TRUST_SET',
  'OAUTH_SETTING_SET', 'OAUTH_KEY_ROTATE', 'OAUTH_GRANT_REV_ALL', 'OAUTH_DCR_PRUNED', 'OAUTH_CONSENT_CLEAR'
));
