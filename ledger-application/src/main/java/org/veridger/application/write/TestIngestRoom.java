// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.TestIngestState;
import org.springframework.stereotype.Component;

/**
 * The room for staged test files, shared by the files of results and the files of manifests, and how a staged file is answered.
 * It is not public: only the operations that stage a test file call it, inside their transaction.
 */
@Component
class TestIngestRoom {

    private final TestIngestRepository ingests;
    private final UploadStagingRepository gateRow;
    private final TestIngestProperties limits;
    private final Clock clock;

    TestIngestRoom(TestIngestRepository ingests, UploadStagingRepository gateRow, TestIngestProperties limits,
            Clock clock) {
        this.ingests = ingests;
        this.gateRow = gateRow;
        this.limits = limits;
        this.clock = clock;
    }

    /**
     * Refuses a new staged file over the limits of open files of the project and of the author, or over the budget. The limit of
     * the author spans every project and the budget the whole server, so the lock of the project does not keep two requests from
     * counting the same room: the counts are read after the row of the upload quota gate is locked, which every request that
     * stages a test file takes until its commit. The attachment steps that lock that row lock no project, so the order project,
     * then gate never waits on itself.
     */
    void require(String project, String author, long size) {
        gateRow.lockQuotaGate();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (ingests.stagedInProject(project, now) >= limits.stagedPerProject()) {
            throw new ConflictException(ConflictCode.ARTIFACT_LIMIT, List.of("test_ingest_project"));
        }
        if (ingests.stagedByAuthor(author, now) >= limits.stagedPerAuthor()) {
            throw new ConflictException(ConflictCode.ARTIFACT_LIMIT, List.of("test_ingest_author"));
        }
        if (ingests.keptBytes() + size > limits.budgetBytes().toBytes()) {
            throw new ConflictException(ConflictCode.ARTIFACT_LIMIT, List.of("test_ingest_budget"));
        }
    }

    /** The file as an answer names it: what it holds so far and, while it is staged, until when it takes chunks. */
    TestResultsResult.Upload answer(TestIngestRepository.Ingest file) {
        long received = file.state() == TestIngestState.STAGED ? ingests.received(file.id()).bytes() : file.byteSize();
        return new TestResultsResult.Upload(file.id(), file.byteSize(), file.fileSha256(), file.format().name(), received,
                file.state().name(), file.state() == TestIngestState.STAGED ? file.purgeAfter() : null);
    }
}
