// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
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

    /** Has a call carried out whose acceptance is committed. */
    @TransactionalEventListener
    public void begin(TestJobs.Begun accepted) {
        jobs.ifAvailable(service -> service.handTo(executor, accepted.key()));
    }

    /**
     * Takes up the calls that nobody carries out and deletes those that have been over for long; a failure of the one does not
     * keep the other from being done.
     */
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void takeUp() {
        jobs.ifAvailable(service -> {
            try {
                service.left().forEach(key -> service.handTo(executor, key));
            } finally {
                service.purge();
            }
        });
    }
}
