-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A persistent admin session family is bound to the credential it signed in with: credential_binding holds a one-way
-- digest (64 hex characters) of the admin token for a token sign-in, or of the issuer and the owner's e-mail address for
-- an OpenID Connect sign-in, never the credential itself. A family restores only while the configured sign-in is its own
-- and the digest of the configured credential is the stored one; otherwise it is revoked as SIGN_IN_CHANGED. A passkey
-- family has no digest (closing or resetting a passkey revokes the passkey families). The families written before this
-- schema have none either: a token or OpenID Connect family among them restores no more, and its owner signs in once again.
ALTER TABLE admin_session_family ADD COLUMN credential_binding VARCHAR(64);

ALTER TABLE admin_session_family DROP CONSTRAINT ck_admin_sess_rev_reason;
ALTER TABLE admin_session_family ADD CONSTRAINT ck_admin_sess_rev_reason CHECK (revocation_reason IS NULL
  OR revocation_reason IN ('LOGOUT', 'REVOKED', 'REVOKED_ALL', 'REUSE_DETECTED', 'CLIENT_MISMATCH', 'PASSKEY_CHANGED',
  'SIGN_IN_CHANGED'));
