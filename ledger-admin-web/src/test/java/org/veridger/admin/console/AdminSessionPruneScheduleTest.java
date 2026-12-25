// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.util.ErrorHandler;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionPruner;

@VeridgerKind("UNIT")
@ResourceLock("the log of org.veridger.admin.console.AdminSessionPruneSchedule")
class AdminSessionPruneScheduleTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0302")
    @Test
    @DisplayName("AdminSessionPruneSchedule registers fixed-delay cleanup task, invokes prune service, and logs a failed cleanup "
            + "as an error with its cause on either scheduler")
    void configuresPruneTaskAndErrorHandlers() {
        AdminSessionPruner pruner = mock(AdminSessionPruner.class);
        AdminSessionProperties properties = new AdminSessionProperties(Duration.ofDays(30), Duration.ofHours(6));
        AdminSessionPruneSchedule schedule = new AdminSessionPruneSchedule(pruner, properties);

        when(pruner.prune(Duration.ofDays(30)))
                .thenReturn(new AdminSessionPruner.Run(0, 0, 1, false))
                .thenReturn(new AdminSessionPruner.Run(1000, 1500, 2, true));

        ScheduledTaskRegistrar registrar = new ScheduledTaskRegistrar();
        schedule.configureTasks(registrar);
        assertThat(registrar.getFixedDelayTaskList()).singleElement().satisfies(task -> {
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofHours(6));
            task.getRunnable().run();
            task.getRunnable().run();
        });
        verify(pruner, times(2)).prune(Duration.ofDays(30));

        AtomicReference<@Nullable ErrorHandler> poolHandler = new AtomicReference<>();
        ThreadPoolTaskScheduler poolScheduler = new ThreadPoolTaskScheduler() {
            @Override
            public void setErrorHandler(ErrorHandler errorHandler) {
                super.setErrorHandler(errorHandler);
                poolHandler.set(errorHandler);
            }
        };
        schedule.scheduledSessionPruneErrorLogging().customize(poolScheduler);
        assertLogsTheFailure(poolHandler.get(), new IllegalStateException("pool cleanup failure"));

        AtomicReference<@Nullable ErrorHandler> virtualHandler = new AtomicReference<>();
        SimpleAsyncTaskScheduler virtualScheduler = new SimpleAsyncTaskScheduler() {
            @Override
            public void setErrorHandler(ErrorHandler errorHandler) {
                super.setErrorHandler(errorHandler);
                virtualHandler.set(errorHandler);
            }
        };
        schedule.virtualScheduledSessionPruneErrorLogging().customize(virtualScheduler);
        assertLogsTheFailure(virtualHandler.get(), new IllegalStateException("virtual cleanup failure"));
    }

    /** {@code handler}, given {@code failure}, writes one line of the level ERROR that carries it. */
    private static void assertLogsTheFailure(@Nullable ErrorHandler handler, Exception failure) {
        Logger logger = (Logger) LoggerFactory.getLogger(AdminSessionPruneSchedule.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try {
            Objects.requireNonNull(handler, "the scheduler got an error handler").handleError(failure);
        } finally {
            logger.detachAppender(events);
        }
        assertThat(events.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo(failure.getMessage());
        });
    }
}
