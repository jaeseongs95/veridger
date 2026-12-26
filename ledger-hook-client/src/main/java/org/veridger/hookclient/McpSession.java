// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import org.jspecify.annotations.Nullable;

/**
 * The MCP session of an agent with the server, as each request to the MCP address of the resident program names it.
 *
 * @param id       the session that the server has given, or null before it has given one
 * @param protocol the version of MCP that the server and the agent have agreed on, or null before that
 */
record McpSession(@Nullable String id, @Nullable String protocol) {

    /** Before the first answer of the server. */
    static final McpSession NONE = new McpSession(null, null);
}
