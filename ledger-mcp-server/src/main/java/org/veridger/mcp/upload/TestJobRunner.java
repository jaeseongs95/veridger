// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestJobs;
import org.veridger.application.write.TestJobs.Outcome;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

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

    /** Accepts the sync of an uploaded manifest or tells where it stands. */
    public Outcome<TestSyncResult> sync(@Nullable String actor, TestSyncCommand command) {
        return begun(service -> service.sync(actor, command));
    }

    /** Accepts the publication of uploaded results or tells where it stands. */
    public Outcome<TestResultsResult> publish(@Nullable String actor, TestResultsCommand command) {
        return begun(service -> service.publish(actor, command));
    }

    private <R> Outcome<R> begun(Function<TestJobs, Outcome<R>> call) {
        TestJobs service = jobs.getIfAvailable();
        if (service == null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_OFF);
        }
        Outcome<R> outcome = call.apply(service);
        if (outcome instanceof Outcome.Accepted<R> accepted && accepted.first()) {
            executor.execute(() -> service.carryOut(accepted.key()));
        }
        return outcome;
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
