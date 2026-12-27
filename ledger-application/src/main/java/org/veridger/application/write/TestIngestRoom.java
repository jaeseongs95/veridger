// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.testformat.IngestLimits;

/**
 * The staged test files, of results and of manifests: whether there is room for one more, how it is kept until its results or its
 * tests are published, and how it is answered.
 * It is not public: only the operations that stage a test file call it, inside their transaction.
 */
@Component
@RequiredArgsConstructor
class TestIngestRoom {

    /** The run that a file of results belongs to and its milestone, or the target milestones of a file of tests. */
    record Destination(@Nullable String milestoneId, @Nullable String runId, @Nullable String targetMilestones) {
    }

    private final TestIngestRepository ingests;
    private final ObjectProvider<TestIngestStore> store;
    private final UploadStagingRepository gateRow;
    private final TestIngestProperties limits;

    /** Refuses a file when this server keeps none. */
    void requireStore() {
        if (store.getIfAvailable() == null) {
            throw ValidationException.invalid("upload", ValidationReason.TEST_INGEST_OFF);
        }
    }

    /** Keeps the place of a file that the author is about to send, when there is room for it. */
    TestIngestRepository.Ingest stage(String project, String author, TestResultsOperation.Upload upload, Destination destination,
            Instant now) {
        requireRoom(project, author, upload.size(), now);
        TestIngestRepository.Ingest file = new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project,
                destination.milestoneId(), destination.runId(), upload.sha256().hex(), upload.size(), upload.format(),
                IngestLimits.PARSER_VERSION, TestIngestState.STAGED, null, null, author, now, now.plus(limits.abandonAfter()),
                destination.targetMilestones(), false);
        ingests.insert(file);
        return file;
    }

    /** The staged file of tests that the author sent for the same milestones before, while it can still be used. */
    Optional<TestIngestRepository.Ingest> stagedManifest(String project, String author, TestResultsOperation.Upload upload,
            Destination destination, Instant now) {
        return ingests.stagedManifest(project, destination.milestoneId(), destination.targetMilestones(), false, author,
                upload.sha256().hex(), upload.size()).filter(file -> file.purgeAfter().isAfter(now));
    }

    /** The file of a run. */
    Optional<TestIngestRepository.Ingest> ofRun(String project, String runId) {
        return ingests.ofRun(project, runId);
    }

    /** A file of results or of tests that the author staged in the project. */
    TestIngestRepository.Ingest require(String project, String author, String ingestId, boolean ofResults) {
        return ingests.find(ingestId).filter(file -> Objects.equals(file.projectId(), project)
                        && Objects.equals(file.createdBy(), author) && (file.runId() != null) == ofResults)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
    }

    /** Marks a file whose content was published and answers it so. */
    TestResultsResult.Upload parsed(TestIngestRepository.Ingest file, Instant now) {
        ingests.markParsed(file.id(), IngestLimits.PARSER_VERSION, now.plus(limits.retention()));
        return answerParsed(file);
    }

    /** As {@link #answer} for a file that was published. */
    static TestResultsResult.Upload answerParsed(TestIngestRepository.Ingest file) {
        return new TestResultsResult.Upload(file.id(), file.byteSize(), file.fileSha256(), file.format().name(), file.byteSize(),
                TestIngestState.PARSED.name(), null);
    }

    /**
     * Refuses a new staged file over the limits of open files of the project and of the author, or over the budget. The limit of
     * the author spans every project and the budget the whole server, so the lock of the project does not keep two requests from
     * counting the same room: the counts are read after the row of the upload quota gate is locked, which every request that
     * stages a test file takes until its commit. The attachment steps that lock that row lock no project, so the order project,
     * then gate never waits on itself.
     */
    private void requireRoom(String project, String author, long size, Instant now) {
        gateRow.lockQuotaGate();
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
