// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.task.SimpleAsyncTaskSchedulerCustomizer;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.veridger.application.admin.AdminSessionPruner;

/**
 * Periodically prunes expired and revoked persistent admin session families (and their tokens) beyond the configured
 * retention period with fixed delay between runs. Each run deletes in bounded batches that commit one by one, up to a limit
 * of batches per run (see {@link AdminSessionPruner}); what a run leaves is taken by the next one.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
@RequiredArgsConstructor
public class AdminSessionPruneSchedule implements SchedulingConfigurer {

    private final AdminSessionPruner pruner;
    private final AdminSessionProperties properties;

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(this::prune, properties.pruneInterval());
    }

    public void prune() {
        AdminSessionPruner.Run run = pruner.prune(properties.retention());
        if (run.deletedFamilies() > 0) {
            LOG.info("Pruned {} expired or revoked admin session families ({} tokens) in {} batches",
                    run.deletedFamilies(), run.deletedTokens(), run.batches());
        }
        if (run.capped()) {
            LOG.info("Admin session pruning reached its batch limit; the next run continues");
        }
    }

    @Bean
    ThreadPoolTaskSchedulerCustomizer scheduledSessionPruneErrorLogging() {
        return scheduler -> scheduler.setErrorHandler(failure -> LOG.error("admin session cleanup failed", failure));
    }

    @Bean
    SimpleAsyncTaskSchedulerCustomizer virtualScheduledSessionPruneErrorLogging() {
        return scheduler -> scheduler.setErrorHandler(failure -> LOG.error("admin session cleanup failed", failure));
    }
}
