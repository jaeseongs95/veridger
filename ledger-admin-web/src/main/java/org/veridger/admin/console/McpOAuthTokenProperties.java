// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The token lifetimes set for the MCP server ({@code ledger.mcp.oauth.*}) as the {@code /oauth} console reads them when both
 * run with one configuration: what applies while the owner has chosen none on the page. An absent one is the built-in default.
 *
 * @param accessTokenTtl  how long an access token is accepted
 * @param refreshTokenTtl how long an approved connection lasts
 */
@ConfigurationProperties(prefix = "ledger.mcp.oauth")
public record McpOAuthTokenProperties(@Nullable Duration accessTokenTtl, @Nullable Duration refreshTokenTtl) {
}
