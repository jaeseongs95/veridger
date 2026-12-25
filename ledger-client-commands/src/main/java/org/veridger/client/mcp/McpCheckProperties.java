// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The bearer token that {@code mcp-check} presents: the setting {@code ledger.mcp.token}, the same key the MCP server reads
 * its token from, so on the server host it comes from the secret store (a configtree property source, stored with
 * {@code secret-set ledger.mcp.token}). It is never given as an option of the command line: the runner refuses it
 * ({@code SECRET_ON_COMMAND_LINE}). It is not checked by Bean Validation (Boot prints the rejected value of a binding violation, and this one is a secret;
 * the command checks it and names only the key), and it never appears in a text made from this record.
 *
 * @param token the bearer token of the agents, or absent
 */
@ConfigurationProperties("ledger.mcp")
public record McpCheckProperties(@Nullable String token) {

    /** The token is a secret: it never appears in a log line or a failure text made from this record. */
    @Override
    public String toString() {
        return "McpCheckProperties[token=<hidden>]";
    }
}
