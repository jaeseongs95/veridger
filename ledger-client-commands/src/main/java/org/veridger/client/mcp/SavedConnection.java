// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.net.URI;
import java.util.Optional;

/** The server that this PC is connected with ({@code connect}), if it is with one. */
@FunctionalInterface
public interface SavedConnection {

    /** The bearer token of the saved connection when it is one with exactly this MCP address. */
    Optional<String> tokenOf(URI server);
}
