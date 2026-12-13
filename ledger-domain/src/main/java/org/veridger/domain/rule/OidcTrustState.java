// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/** Lifecycle state of a project CI OIDC trust policy ({@code test_oidc_trust}). */
public enum OidcTrustState {
    ACTIVE,
    PAUSED,
    REVOKED
}
