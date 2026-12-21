-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A persistent admin session family is bound to the credential it signed in with, never storing the credential itself.
-- For a token sign-in, credential_binding holds a one-way digest of the admin token.
-- For an OpenID Connect sign-in, it holds a one-way digest of the issuer and the owner's email address.
-- The digest names its algorithm first, so a later algorithm can replace it.
-- The token digest uses slow key derivation (PBKDF2-HMAC-SHA-256 with its iteration count and installation salt).
-- The OpenID Connect digest uses SHA-256.
-- A family restores only when the configured sign-in matches and the credential digest matches the stored digest.
-- Otherwise, it is revoked as SIGN_IN_CHANGED.
-- A passkey family has no digest because closing or resetting a passkey revokes the passkey families.
-- Families created before this schema also have no digest.
-- Existing token or OpenID Connect families are no longer restored, and the owner must sign in again.
ALTER TABLE admin_session_family ADD COLUMN credential_binding VARCHAR(200);

-- The installation salt for the token digest is random and not a secret.
-- The server writes it once when first needed (empty until then).
-- This prevents digests from one installation from being guessed with work done for another.
ALTER TABLE admin_session_policy ADD COLUMN credential_salt VARCHAR(64);

ALTER TABLE admin_session_family DROP CONSTRAINT ck_admin_sess_rev_reason;
ALTER TABLE admin_session_family ADD CONSTRAINT ck_admin_sess_rev_reason CHECK (revocation_reason IS NULL
  OR revocation_reason IN ('LOGOUT', 'REVOKED', 'REVOKED_ALL', 'REUSE_DETECTED', 'CLIENT_MISMATCH', 'PASSKEY_CHANGED',
  'SIGN_IN_CHANGED'));
