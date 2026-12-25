// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import org.springframework.http.HttpHeaders;

/**
 * The MCP session of an agent with the server.
 *
 * @param headers    the headers of the request of the agent: they name the session, and the server gets them with every request
 * @param connection the server that the session is with
 */
record AgentSession(HttpHeaders headers, ServerConnection connection) {

    /** The same session, but the server does not pack its answer: this program reads it. */
    AgentSession unpacked() {
        HttpHeaders left = new HttpHeaders();
        left.addAll(headers);
        left.remove(HttpHeaders.ACCEPT_ENCODING);
        left.remove(HttpHeaders.CONTENT_LENGTH);
        return new AgentSession(left, connection);
    }
}
