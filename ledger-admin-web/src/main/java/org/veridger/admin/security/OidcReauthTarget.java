// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.stereotype.Component;

/**
 * Resolves the configured OIDC client registration id for forced re-authentication redirects without exposing
 * Spring's {@code ClientRegistrationRepository} type to the {@code org.veridger.admin.console} package.
 */
@Component
public final class OidcReauthTarget {

    private final ObjectProvider<ClientRegistrationRepository> clients;

    public OidcReauthTarget(ObjectProvider<ClientRegistrationRepository> clients) {
        this.clients = clients;
    }

    /** Returns the first configured OIDC client registration id, or empty when OIDC is not configured. */
    public Optional<String> firstRegistrationId() {
        ClientRegistrationRepository repo = clients.getIfAvailable();
        if (repo instanceof InMemoryClientRegistrationRepository inMemory) {
            for (ClientRegistration reg : inMemory) {
                if (reg != null && reg.getRegistrationId() != null) {
                    return Optional.of(reg.getRegistrationId());
                }
            }
        }
        return Optional.empty();
    }
}
