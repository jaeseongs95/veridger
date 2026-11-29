-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The public key of a client PC account (Ed25519, X.509 DER in base64): the hook of that account signs the author
-- attestation of every MCP write and of whoami with the private half. Registered by the owner only (ledger-cli
-- host-key-register), never through a tool. A key is closed, never deleted: revoked_at is set and both key columns become
-- revoked:<id>, so the label and the key can be registered again later. label_key and fingerprint_key hold the label and
-- the fingerprint while the key is live (plain UNIQUE constraints: at most one live key per label and per fingerprint).
CREATE TABLE host_key (
  id BIGINT NOT NULL,
  label VARCHAR(100) NOT NULL,
  public_key VARCHAR(128) NOT NULL,
  fingerprint VARCHAR(64) NOT NULL,
  registered_by VARCHAR(300) NOT NULL,
  registered_at TIMESTAMP NOT NULL,
  revoked_at TIMESTAMP,
  note VARCHAR(500),
  label_key VARCHAR(300) NOT NULL,
  fingerprint_key VARCHAR(100) NOT NULL,
  CONSTRAINT pk_host_key PRIMARY KEY (id),
  CONSTRAINT uq_host_key_label UNIQUE (label_key),
  CONSTRAINT uq_host_key_fingerprint UNIQUE (fingerprint_key),
  CONSTRAINT ck_host_key_revoked CHECK (revoked_at IS NULL OR revoked_at >= registered_at)
);

ALTER TABLE id_counter DROP CONSTRAINT ck_id_counter_name;
ALTER TABLE id_counter ADD CONSTRAINT ck_id_counter_name CHECK (name IN ('HISTORY', 'DELIVERABLE', 'ISSUE_CASE',
  'SESSION_GRANT', 'SESSION_KEY', 'SESSION_TOKEN', 'OWNER_AUDIT', 'HOST_KEY'));
INSERT INTO id_counter (name, issued_no) VALUES ('HOST_KEY', 0);

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN ('GRANT_ISSUED', 'GRANT_REVOKED',
  'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'PROJECT_EDITED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'SESSION_ALIAS_SET', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT', 'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED'));
