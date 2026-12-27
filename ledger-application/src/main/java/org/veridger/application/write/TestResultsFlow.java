// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestJobs.Outcome;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The one entry of {@code ledger_test_results}: results written inline or a file to stage go to {@link TestSyncService}, and
 * an {@code ingest_id} alone publishes the file that arrived through {@link TestIngestService}. A server that does not take
 * files (no attachment directory) refuses an {@code ingest_id} with {@code TEST_INGEST_OFF}.
 */
@Component
@RequiredArgsConstructor
public class TestResultsFlow {

    private final TestSyncService inline;
    private final ObjectProvider<TestIngestService> files;
    private final ObjectProvider<TestJobs> jobs;

    /**
     * As {@link #record(String, TestResultsCommand)}, or with {@code background} the server does the work of the file by itself: the call is accepted,
     * and sent again it gets where the work stands and at last the answer.
     */
    public Outcome<TestResultsResult> record(@Nullable String actor, TestResultsCommand command, @Nullable Boolean background) {
        if (!Boolean.TRUE.equals(background)) {
            return new Outcome.Answered<>(record(actor, command));
        }
        TestJobs service = jobs.getIfAvailable();
        if (service == null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_OFF);
        }
        return service.publish(actor, command);
    }

    public TestResultsResult record(@Nullable String actor, TestResultsCommand command) {
        if (command.ingestId() == null || command.results() != null || command.upload() != null) {
            return inline.results(actor, command);
        }
        TestIngestService service = files.getIfAvailable();
        if (service == null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_OFF);
        }
        return service.publish(actor, command);
    }
}
