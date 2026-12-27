// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestJobs;

/**
 * Gives the calls that the server carries out by itself ({@link TestJobs}) to the task executor of Spring
 * ({@code applicationTaskExecutor}), whose threads and shutdown Spring owns: each when it is accepted, and those that a stopped
 * server left when this one looks for them.
 */
@Component
public class TestJobRunner {

    private final ObjectProvider<TestJobs> jobs;
    private final Executor executor;

    public TestJobRunner(ObjectProvider<TestJobs> jobs, @Qualifier("applicationTaskExecutor") Executor executor) {
        this.jobs = jobs;
        this.executor = executor;
    }

    /** Has a call carried out that was just accepted. */
    @EventListener
    public void begin(TestJobs.Begun accepted) {
        jobs.ifAvailable(service -> executor.execute(() -> service.carryOut(accepted.key())));
    }

    /** Takes up the calls that nobody carries out and deletes those that have been over for long. */
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void takeUp() {
        jobs.ifAvailable(service -> {
            service.left().forEach(key -> executor.execute(() -> service.carryOut(key)));
            service.purge();
        });
    }
}
