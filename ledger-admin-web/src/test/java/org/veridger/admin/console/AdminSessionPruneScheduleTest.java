// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.util.ErrorHandler;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.database.repository.AdminSessionRepository.PruneResult;

class AdminSessionPruneScheduleTest {

    @Test
    @DisplayName("AdminSessionPruneSchedule registers fixed-delay cleanup task, invokes prune service, and configures error handlers")
    void configuresPruneTaskAndErrorHandlers() {
        AdminSessionService service = mock(AdminSessionService.class);
        AdminSessionProperties properties = new AdminSessionProperties(Duration.ofDays(30), Duration.ofHours(6));
        AdminSessionPruneSchedule schedule = new AdminSessionPruneSchedule(service, properties);

        when(service.pruneExpiredAndRevoked(Duration.ofDays(30)))
                .thenReturn(new PruneResult(0, 0))
                .thenReturn(new PruneResult(3, 5));

        ScheduledTaskRegistrar registrar = new ScheduledTaskRegistrar();
        schedule.configureTasks(registrar);
        assertThat(registrar.getFixedDelayTaskList()).singleElement().satisfies(task -> {
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofHours(6));
            task.getRunnable().run();
            task.getRunnable().run();
        });
        verify(service, times(2)).pruneExpiredAndRevoked(Duration.ofDays(30));

        AtomicReference<ErrorHandler> poolHandler = new AtomicReference<>();
        ThreadPoolTaskScheduler poolScheduler = new ThreadPoolTaskScheduler() {
            @Override
            public void setErrorHandler(ErrorHandler errorHandler) {
                super.setErrorHandler(errorHandler);
                poolHandler.set(errorHandler);
            }
        };
        schedule.scheduledSessionPruneErrorLogging().customize(poolScheduler);
        assertThat(poolHandler.get()).isNotNull();
        poolHandler.get().handleError(new IllegalStateException("pool cleanup failure"));

        AtomicReference<ErrorHandler> virtualHandler = new AtomicReference<>();
        SimpleAsyncTaskScheduler virtualScheduler = new SimpleAsyncTaskScheduler() {
            @Override
            public void setErrorHandler(ErrorHandler errorHandler) {
                super.setErrorHandler(errorHandler);
                virtualHandler.set(errorHandler);
            }
        };
        schedule.virtualScheduledSessionPruneErrorLogging().customize(virtualScheduler);
        assertThat(virtualHandler.get()).isNotNull();
        virtualHandler.get().handleError(new IllegalStateException("virtual cleanup failure"));
    }
}
