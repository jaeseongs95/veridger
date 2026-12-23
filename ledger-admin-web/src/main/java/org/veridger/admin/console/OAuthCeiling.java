// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Objects;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;

/**
 * Resolves the server-configuration ceiling ({@link YamlCeiling}) for the {@code /oauth} console from
 * {@link OAuthUiProperties} and the co-located settings of the MCP server ({@link McpOAuthProperties}).
 */
@Component
public class OAuthCeiling {

    private final OAuthUiProperties ui;
    private final McpOAuthProperties mcp;

    public OAuthCeiling(OAuthUiProperties ui, McpOAuthProperties mcp) {
        this.ui = ui;
        this.mcp = mcp;
    }

    /** Returns the effective YAML ceiling that DB-backed {@code oauth_setting} values may narrow but never exceed. */
    public YamlCeiling current() {
        boolean enabled = ui.enabled() && Objects.requireNonNullElse(mcp.enabled(), true);
        return new YamlCeiling(enabled, mcp.dcrEnabled(),
                Objects.requireNonNullElse(mcp.dcrMaxClients(), OAuthSettingService.DEFAULT_DCR_MAX_CLIENTS),
                Objects.requireNonNullElse(mcp.pruneRetention(), OAuthSettingService.DEFAULT_PRUNE_RETENTION));
    }
}
