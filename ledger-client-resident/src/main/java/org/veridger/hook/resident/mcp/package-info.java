// SPDX-License-Identifier: AGPL-3.0-or-later

/**
 * The way of the agents of this PC to the server: the light client that an agent runs hands its MCP messages to this program, which
 * sends them on with the token of the server, which no agent has. The word {@code connect} says which server that is.
 * A value is never null unless its type says {@code @Nullable}.
 */
@NullMarked
package org.veridger.hook.resident.mcp;

import org.jspecify.annotations.NullMarked;
