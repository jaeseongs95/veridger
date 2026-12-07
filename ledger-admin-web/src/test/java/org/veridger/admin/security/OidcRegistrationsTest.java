// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

/** The security chain of the admin web needs a client registration for the OpenID Connect sign-in. */
class OidcRegistrationsTest {

    @Test
    @DisplayName("ANS-08: the security chain of the admin web refuses to start the OpenID Connect sign-in without a client "
            + "registration, naming the setting it needs, and starts it with the registrations there are")
    void ans08_theOidcSignInNeedsAClientRegistration() {
        assertThatThrownBy(() -> AdminSecurityConfiguration.oidcRegistrations(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ledger.admin.sign-in=oidc needs a client registration "
                        + "(spring.security.oauth2.client.registration.*)");
        ClientRegistrationRepository registrations = id -> null;
        assertThat(AdminSecurityConfiguration.oidcRegistrations(registrations)).isSameAs(registrations);
    }
}
