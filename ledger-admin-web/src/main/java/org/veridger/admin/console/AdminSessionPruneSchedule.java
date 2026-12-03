// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.task.SimpleAsyncTaskSchedulerCustomizer;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.database.repository.AdminSessionRepository.PruneResult;

/**
 * Periodically prunes expired and revoked persistent admin session families (and their tokens) beyond the configured
 * retention period with fixed delay between runs.
 */
@Configuration(proxyBeanMethods = false)
public class AdminSessionPruneSchedule implements SchedulingConfigurer {

    private static final Logger LOG = LoggerFactory.getLogger(AdminSessionPruneSchedule.class);

    private final AdminSessionService sessions;
    private final AdminSessionProperties properties;

    public AdminSessionPruneSchedule(AdminSessionService sessions, AdminSessionProperties properties) {
        this.sessions = sessions;
        this.properties = properties;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(this::prune, properties.pruneInterval());
    }

    public void prune() {
        PruneResult result = sessions.pruneExpiredAndRevoked(properties.retention());
        if (result.deletedFamilies() > 0) {
            LOG.info("Pruned {} expired or revoked admin session families ({} tokens)",
                    result.deletedFamilies(), result.deletedTokens());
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
