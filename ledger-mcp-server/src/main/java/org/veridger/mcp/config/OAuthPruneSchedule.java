// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.mcp.oauth.ConditionalOnOAuth;

/**
 * Periodically prunes expired OAuth authorization codes and expired or revoked OAuth token families past the
 * configured retention grace.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnOAuth
public class OAuthPruneSchedule implements SchedulingConfigurer {

    private final OAuthPruner pruner;
    private final LedgerMcpProperties properties;

    public OAuthPruneSchedule(OAuthPruner pruner, LedgerMcpProperties properties) {
        this.pruner = pruner;
        this.properties = properties;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(() -> pruner.prune(properties.oauth().pruneRetention()),
                properties.oauth().pruneInterval());
    }
}
