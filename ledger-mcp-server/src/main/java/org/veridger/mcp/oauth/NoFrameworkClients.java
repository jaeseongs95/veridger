// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * The client repository that the configurer of the authorization server requires. Clients are read and written by the
 * application services alone: the providers of the framework that would ask here are removed, and nothing is stored.
 */
@NullMarked
final class NoFrameworkClients implements RegisteredClientRepository {

    @Override
    public void save(RegisteredClient registeredClient) {
        throw new UnsupportedOperationException("clients are registered by the application services");
    }

    @Override
    public @Nullable RegisteredClient findById(String id) {
        return null;
    }

    @Override
    public @Nullable RegisteredClient findByClientId(String clientId) {
        return null;
    }
}
