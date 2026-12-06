// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/** Reason recorded when an {@code oauth_token_family} row is revoked. */
public enum OAuthRevocationReason {
    OWNER_REVOKED,
    CLIENT_REVOKED,
    TOKEN_REVOKED,
    REUSE_DETECTED,
    CODE_REPLAY
}
