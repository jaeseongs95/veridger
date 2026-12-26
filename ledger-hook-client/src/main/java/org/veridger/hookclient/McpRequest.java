// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import org.jspecify.annotations.Nullable;

/**
 * A request to the MCP address of the resident program.
 *
 * @param method   the method of HTTP: POST sends a message, GET listens to the messages of the server, DELETE ends the session
 * @param session  the MCP session that the server has given, or null before it has given one
 * @param protocol the version of MCP that the server and the agent have agreed on, or null before that
 * @param message  the message, empty for a request that has none
 */
record McpRequest(String method, @Nullable String session, @Nullable String protocol, byte[] message) {
}
