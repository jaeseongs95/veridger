// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.veridger.client.ClientCommands;
import org.veridger.client.mcp.OAuthCallbacks;
import org.veridger.hook.resident.mcp.ServerConnections;

/** The commands of {@code ledger-cli} in this program. */
@Configuration(proxyBeanMethods = false)
class CommandConfiguration {

    /** The way back of a browser sign-in is an address of the web server of this program. */
    @Bean
    OAuthCallbacks oauthCallbacks(Environment environment) {
        return new OAuthCallbacks(() -> environment.getRequiredProperty("local.server.port", Integer.class));
    }

    /**
     * The commands, which the first one that comes makes: a hook call finds a program that runs or starts one, and must not wait for
     * what it does not need.
     */
    @Bean
    @Lazy
    ClientCommands clientCommands(OAuthCallbacks callbacks, ServerConnections connections) {
        return new ClientCommands(callbacks, connections::tokenOf, _ -> {
        });
    }
}
