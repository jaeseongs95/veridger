// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/** Closed set of revocation reasons persisted in {@code admin_session_family.revocation_reason}. */
public enum AdminSessionRevocationReason {
    LOGOUT,
    REVOKED,
    REVOKED_ALL,
    REUSE_DETECTED,
    CLIENT_MISMATCH,
    PASSKEY_CHANGED,
    SIGN_IN_CHANGED
}
