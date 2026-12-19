// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The OAuth settings of the MCP server ({@code ledger.mcp.oauth.*}) as the {@code /oauth} console reads them when both run
 * with one configuration: they are the ceiling that the settings of the console may narrow ({@link OAuthCeiling}). A setting
 * that is absent takes the default of the console.
 *
 * @param enabled       whether the MCP server serves OAuth; absent: as the admin web ({@link OAuthUiProperties#enabled()})
 * @param dcrEnabled    whether the MCP server accepts dynamic client registration
 * @param dcrMaxClients the most dynamically registered clients; absent: {@code OAuthSettingService.DEFAULT_DCR_MAX_CLIENTS}
 * @param pruneRetention how long ended grants are kept; absent: {@code OAuthSettingService.DEFAULT_PRUNE_RETENTION}
 */
@ConfigurationProperties(prefix = "ledger.mcp.oauth")
public record McpOAuthProperties(@Nullable Boolean enabled, boolean dcrEnabled, @Nullable Integer dcrMaxClients,
        @Nullable Duration pruneRetention) {
}
