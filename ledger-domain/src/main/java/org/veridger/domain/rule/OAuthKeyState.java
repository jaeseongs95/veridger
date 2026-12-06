// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/** Lifecycle state of an OAuth 2.1 Ed25519 signing key row in {@code oauth_signing_key}. */
public enum OAuthKeyState {
    ACTIVE,
    VERIFY_ONLY,
    RETIRED
}
