// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.net.URI;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The server that this PC works with, and how the agents of the PC reach it through this program.
 *
 * @param server      the MCP address of the server
 * @param token       the bearer token of the server, which the agents never see
 * @param agentSecret the bearer token that an agent of this PC sends to this program instead
 * @param port        the port of the loopback address that the agents send to
 */
record ServerConnection(URI server, String token, String agentSecret, int port) {

    /** The MCP address for the settings of the agents. */
    String agentAddress() {
        return UriComponentsBuilder.newInstance().scheme("http").host(AgentPort.HOST).port(port).path(AgentAccess.PATH)
                .toUriString();
    }

    @Override
    public String toString() {
        return "ServerConnection[server=" + server + ", token=<hidden>, agentSecret=<hidden>, port=" + port + "]";
    }
}
