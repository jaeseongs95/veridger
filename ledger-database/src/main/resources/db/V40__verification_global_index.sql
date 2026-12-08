-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Global ordering indexes for cross-project verification lists (newest recorded records and waived completions first).
CREATE INDEX ix_verification_rec ON verification (recorded_at, id);
CREATE INDEX ix_vw_waived ON verification_waiver (waived_at, history_id);

-- Widen oauth_auth_code.client_state from VARCHAR(1000) to VARCHAR(4096) via an ANSI table rebuild so long OAuth 2.1
-- client state payloads round-trip across every supported DBMS. The application account needs its grants on the
-- rebuilt table again (ledger-cli migrate --app-account).
CREATE TABLE oauth_acode_rebuild (
  id BIGINT NOT NULL,
  handoff_hash VARCHAR(64) NOT NULL,
  code_hash VARCHAR(64),
  client_id VARCHAR(64) NOT NULL,
  author_id VARCHAR(200) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  redirect_uri VARCHAR(2000) NOT NULL,
  client_state VARCHAR(4096),
  code_challenge VARCHAR(128) NOT NULL,
  resource_uri VARCHAR(1000) NOT NULL,
  granted_scopes VARCHAR(500) NOT NULL,
  issued_at TIMESTAMP NOT NULL,
  handoff_expires_at TIMESTAMP NOT NULL,
  handed_off_at TIMESTAMP,
  expires_at TIMESTAMP NOT NULL,
  consumed_at TIMESTAMP,
  family_id VARCHAR(36),
  CONSTRAINT pk_oauth_acode_rebuild PRIMARY KEY (id)
);

INSERT INTO oauth_acode_rebuild (id, handoff_hash, code_hash, client_id, author_id, owner_identity, redirect_uri,
  client_state, code_challenge, resource_uri, granted_scopes, issued_at, handoff_expires_at, handed_off_at, expires_at,
  consumed_at, family_id)
SELECT id, handoff_hash, code_hash, client_id, author_id, owner_identity, redirect_uri, client_state, code_challenge,
  resource_uri, granted_scopes, issued_at, handoff_expires_at, handed_off_at, expires_at, consumed_at, family_id
FROM oauth_auth_code;

DROP TABLE oauth_auth_code;

CREATE TABLE oauth_auth_code (
  id BIGINT NOT NULL,
  handoff_hash VARCHAR(64) NOT NULL,
  code_hash VARCHAR(64),
  client_id VARCHAR(64) NOT NULL,
  author_id VARCHAR(200) NOT NULL,
  owner_identity VARCHAR(300) NOT NULL,
  redirect_uri VARCHAR(2000) NOT NULL,
  client_state VARCHAR(4096),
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

INSERT INTO oauth_auth_code (id, handoff_hash, code_hash, client_id, author_id, owner_identity, redirect_uri,
  client_state, code_challenge, resource_uri, granted_scopes, issued_at, handoff_expires_at, handed_off_at, expires_at,
  consumed_at, family_id)
SELECT id, handoff_hash, code_hash, client_id, author_id, owner_identity, redirect_uri, client_state, code_challenge,
  resource_uri, granted_scopes, issued_at, handoff_expires_at, handed_off_at, expires_at, consumed_at, family_id
FROM oauth_acode_rebuild;

DROP TABLE oauth_acode_rebuild;

CREATE INDEX ix_oauth_acode_code ON oauth_auth_code (code_hash);
CREATE INDEX ix_oauth_acode_exp ON oauth_auth_code (expires_at);
CREATE INDEX ix_oauth_acode_client ON oauth_auth_code (client_id);
