// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.mcp.oauth.ConditionalOnOAuth;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;

/**
 * Periodically ends the OAuth connections without an unused refresh token whose last access token has expired (their
 * expiry is brought forward to it). Then it prunes expired OAuth authorization codes, and expired or revoked OAuth token
 * families past the configured retention grace. The first run is at the start, so connections stored by an earlier
 * version are ended then.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnOAuth
public class OAuthPruneSchedule implements SchedulingConfigurer {

    private final OAuthPruner pruner;
    private final LedgerMcpProperties properties;
    private final OAuthEndpointPolicy endpointPolicy;

    public OAuthPruneSchedule(OAuthPruner pruner, LedgerMcpProperties properties, OAuthEndpointPolicy endpointPolicy) {
        this.pruner = pruner;
        this.properties = properties;
        this.endpointPolicy = endpointPolicy;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(() -> {
            pruner.endConnectionsWithoutRefreshToken(endpointPolicy.existingTokenRetentionWindow());
            pruner.prune(endpointPolicy.effectivePruneRetention());
        }, properties.oauth().pruneInterval());
    }
}
