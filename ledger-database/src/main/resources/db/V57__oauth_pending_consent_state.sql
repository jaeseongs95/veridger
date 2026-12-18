-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V57: widen oauth_pending_consent.client_state from VARCHAR(1000) to VARCHAR(4096), the longest state that the
-- authorization endpoint accepts and that oauth_auth_code.client_state already keeps (V40). ANSI table rebuild; the
-- application account needs its grants on the rebuilt table again (ledger-cli migrate --app-account).
CREATE TABLE oauth_pend_rebuild (
  consent_id VARCHAR(64) NOT NULL,
  client_id VARCHAR(64) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  redirect_uri VARCHAR(2000) NOT NULL,
  client_state VARCHAR(4096),
  code_challenge VARCHAR(128) NOT NULL,
  resource_uri VARCHAR(1000) NOT NULL,
  granted_scopes VARCHAR(500) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  consumed_at TIMESTAMP,
  CONSTRAINT pk_oauth_pend_rebuild PRIMARY KEY (consent_id)
);

INSERT INTO oauth_pend_rebuild (consent_id, client_id, owner_identity, redirect_uri, client_state, code_challenge,
  resource_uri, granted_scopes, created_at, expires_at, consumed_at)
SELECT consent_id, client_id, owner_identity, redirect_uri, client_state, code_challenge, resource_uri, granted_scopes,
  created_at, expires_at, consumed_at
FROM oauth_pending_consent;

DROP TABLE oauth_pending_consent;

CREATE TABLE oauth_pending_consent (
  consent_id VARCHAR(64) NOT NULL,
  client_id VARCHAR(64) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  redirect_uri VARCHAR(2000) NOT NULL,
  client_state VARCHAR(4096),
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

INSERT INTO oauth_pending_consent (consent_id, client_id, owner_identity, redirect_uri, client_state, code_challenge,
  resource_uri, granted_scopes, created_at, expires_at, consumed_at)
SELECT consent_id, client_id, owner_identity, redirect_uri, client_state, code_challenge, resource_uri, granted_scopes,
  created_at, expires_at, consumed_at
FROM oauth_pend_rebuild;

DROP TABLE oauth_pend_rebuild;

CREATE INDEX ix_oauth_pend_client ON oauth_pending_consent (client_id, created_at);
CREATE INDEX ix_oauth_pend_exp ON oauth_pending_consent (expires_at);
