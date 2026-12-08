// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import org.veridger.domain.rule.AdminSignInMethod;

/**
 * How the owner signs in to the admin web ({@code ledger.admin.sign-in}, exactly one): the fixed admin token (the personal
 * edition), OpenID Connect with the one e-mail address of the owner, or a passkey. Every owner write is approved with a passkey
 * whichever is chosen.
 */
public enum SignInMethod {
    TOKEN, OIDC, PASSKEY;

    /** Maps this configuration enum to the persisted domain sign-in method enum. */
    public AdminSignInMethod toAdminSignInMethod() {
        return switch (this) {
            case TOKEN -> AdminSignInMethod.TOKEN;
            case OIDC -> AdminSignInMethod.OIDC;
            case PASSKEY -> AdminSignInMethod.PASSKEY;
        };
    }
}
