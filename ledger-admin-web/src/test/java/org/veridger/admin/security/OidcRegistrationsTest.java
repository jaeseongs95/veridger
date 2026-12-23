// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The security chain of the admin web needs a client registration for the OpenID Connect sign-in. */
@VeridgerKind("UNIT")
class OidcRegistrationsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6000")
    @Test
    @DisplayName("ANS-08: the security chain of the admin web refuses to start the OpenID Connect sign-in without a client "
            + "registration, naming the setting it needs, and starts it with the registrations there are")
    void ans08_theOidcSignInNeedsAClientRegistration() {
        ObjectProvider<ClientRegistrationRepository> none = new StaticListableBeanFactory()
                .getBeanProvider(ClientRegistrationRepository.class);
        assertThatThrownBy(() -> AdminSecurityConfiguration.oidcRegistrations(none))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ledger.admin.sign-in=oidc needs a client registration "
                        + "(spring.security.oauth2.client.registration.*)");
        ClientRegistrationRepository registrations = _ -> null;
        ObjectProvider<ClientRegistrationRepository> one = new StaticListableBeanFactory(
                Map.of("registrations", registrations)).getBeanProvider(ClientRegistrationRepository.class);
        assertThat(AdminSecurityConfiguration.oidcRegistrations(one)).isSameAs(registrations);
    }
}
