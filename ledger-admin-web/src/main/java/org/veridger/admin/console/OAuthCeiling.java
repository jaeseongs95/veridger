// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Duration;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;

/**
 * Resolves the server-configuration ceiling ({@link YamlCeiling}) for the {@code /oauth} console from
 * {@link OAuthUiProperties} and any co-located {@code ledger.mcp.oauth.*} settings in {@link Environment}, without
 * altering the documented configuration surface of {@link OAuthUiProperties}.
 */
@Component
public class OAuthCeiling {

    private final OAuthUiProperties ui;
    private final Environment environment;

    public OAuthCeiling(OAuthUiProperties ui, Environment environment) {
        this.ui = ui;
        this.environment = environment;
    }

    /** Returns the effective YAML ceiling that DB-backed {@code oauth_setting} values may narrow but never exceed. */
    public YamlCeiling current() {
        boolean mcpEnabled = environment.getProperty("ledger.mcp.oauth.enabled", Boolean.class, ui.enabled());
        boolean enabled = ui.enabled() && mcpEnabled;
        boolean dcrEnabled = environment.getProperty("ledger.mcp.oauth.dcr-enabled", Boolean.class, false);
        int dcrMaxClients = environment.getProperty("ledger.mcp.oauth.dcr-max-clients", Integer.class,
                OAuthSettingService.DEFAULT_DCR_MAX_CLIENTS);
        Duration pruneRetention = environment.getProperty("ledger.mcp.oauth.prune-retention", Duration.class,
                OAuthSettingService.DEFAULT_PRUNE_RETENTION);
        return new YamlCeiling(enabled, dcrEnabled, dcrMaxClients, pruneRetention);
    }
}
