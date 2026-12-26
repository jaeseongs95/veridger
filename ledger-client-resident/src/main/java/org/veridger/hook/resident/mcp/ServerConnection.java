// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.net.URI;

/**
 * The server that this PC works with.
 *
 * @param server the MCP address of the server
 * @param token  the bearer token of the server, which the agents never see
 */
record ServerConnection(URI server, String token) {

    @Override
    public String toString() {
        return "ServerConnection[server=" + server + ", token=<hidden>]";
    }
}
