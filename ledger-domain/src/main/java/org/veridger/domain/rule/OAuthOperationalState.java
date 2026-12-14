// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/**
 * Runtime operational state of the OAuth 2.1 authorization server stored in {@code oauth_setting}.
 * Server configuration ({@code local.yaml}) remains the hard upper bound: {@link #ON} takes effect only when
 * {@code enabled=true} in configuration.
 */
public enum OAuthOperationalState {
    /** Authorization, registration (when allowed), token issuance, refresh, and bearer access operate normally. */
    ON,
    /** New authorizations, dynamic registrations, and authorization-code exchanges return temporarily_unavailable; existing tokens and refreshes continue. */
    PAUSED,
    /** Authorization, token, and registration endpoints return 404 and OAuth bearer tokens are rejected while stored data is preserved. */
    OFF
}
