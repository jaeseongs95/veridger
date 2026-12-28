// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.veridger.client.ClientCommands;
import org.veridger.hook.resident.mcp.ServerConnections;

/** The commands of {@code ledger-cli} in this program. */
@Configuration(proxyBeanMethods = false)
class CommandConfiguration {

    /**
     * The commands, which the first one that comes makes: a hook call finds a program that runs or starts one, and must not wait for
     * what it does not need. The way back of a browser sign-in is an address of the web server of this program, which serves it from
     * then on.
     */
    @Bean
    @Lazy
    ClientCommands clientCommands(ServerConnections connections, Environment environment, SignInAccess signIns) {
        ClientCommands commands = new ClientCommands(() -> environment.getRequiredProperty("local.server.port", Integer.class),
                connections::tokenOf, _ -> {
                });
        signIns.open(commands.callbacks());
        return commands;
    }
}
