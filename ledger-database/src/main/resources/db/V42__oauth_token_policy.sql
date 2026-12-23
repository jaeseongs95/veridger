-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Singleton policy storing optional owner-configured OAuth 2.1 access and refresh token lifetimes.
-- When both columns are NULL, the MCP server uses its local.yaml settings (default 15-minute access, 30-day refresh).
-- When set, access is from 1 minute to 24 hours (60 to 86400 seconds).
-- Refresh is from 5 minutes to 365 days (300 to 31536000 seconds) and strictly longer than access.
CREATE TABLE oauth_token_policy (
  id INTEGER NOT NULL,
  access_ttl_seconds INTEGER,
  refresh_ttl_seconds INTEGER,
  updated_by VARCHAR(300),
  updated_at TIMESTAMP,
  CONSTRAINT pk_oauth_token_policy PRIMARY KEY (id),
  CONSTRAINT ck_oauth_token_policy_id CHECK (id = 1),
  CONSTRAINT ck_oauth_token_policy_access CHECK (access_ttl_seconds IS NULL OR (access_ttl_seconds >= 60 AND access_ttl_seconds <= 86400)),
  CONSTRAINT ck_oauth_token_policy_refresh CHECK (refresh_ttl_seconds IS NULL OR (refresh_ttl_seconds >= 300 AND refresh_ttl_seconds <= 31536000)),
  CONSTRAINT ck_oauth_token_policy_pair CHECK (
    (access_ttl_seconds IS NULL AND refresh_ttl_seconds IS NULL)
    OR (access_ttl_seconds IS NOT NULL AND refresh_ttl_seconds IS NOT NULL AND refresh_ttl_seconds > access_ttl_seconds)
  )
);

INSERT INTO oauth_token_policy (id) VALUES (1);

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE',
  'OAUTH_CLIENT_ADDED', 'OAUTH_CLIENT_EDITED', 'OAUTH_CLIENT_REVOKED', 'OAUTH_GRANT_ISSUED', 'OAUTH_GRANT_REVOKED',
  'OAUTH_KEY_RETIRED', 'OAUTH_TTL_SET', 'SIGN_IN_CHANGED', 'CRIT_LINK_RESTORED', 'CRIT_LINK_DISCARDED'
));
