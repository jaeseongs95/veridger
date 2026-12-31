// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.function.Supplier;
import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.JUnitXmlReader;
import org.veridger.testformat.TestFileSyntax;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.XmlCaseMerger;
import org.veridger.application.write.TestIngestSteps.Start;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Component;

/**
 * Publishes a run whose results came as a file. The file is read outside any transaction, one chunk at a time; its cases are
 * resolved against the revision of the plan the run is bound to; its results are written in shards, each in a short transaction
 * of its own, and the run is sealed. A short transaction of {@link TestResultsOperation} then publishes it. A file that cannot be
 * read publishes nothing: the run is FAILED_IMPORT and the file FAILED with the problem and its line, never with its content.
 *
 * <p>It opens no transaction: each database step is one of {@link TestIngestSteps}.
 *
 * <p>Calling it again goes on where it stopped: a shard that is written already is not written again, a sealed run is only
 * published, and a published run answers the same.
 */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestIngestService {

    private final TestIngestSteps steps;
    private final TestIngestStore store;
    private final TestIngestProperties limits;
    private final TestSyncService publisher;
    private final Supplier<XmlCaseMerger> mergers;

    /** Reads the file of {@code command.ingestId()} into its run if it was not read yet, then publishes the run. */
    public TestResultsResult publish(@Nullable String actor, TestResultsCommand command) {
        if (command.ingestId() == null || command.results() != null || command.upload() != null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "results, upload",
                    "ingest_id");
        }
        // a key that is answered gets its answer, or its refusal, before anything of a file is read or written
        if (publisher.resultsReceipt(actor, command.operationKey(), command.projectId())
                instanceof ReceiptService.LoadedReceipt.Found) {
            return publisher.results(actor, command);
        }
        Start start = steps.start(actor, command.operationKey(), ProjectId.of(command.projectId()),
                TestResultsOperation.ingestId(command.ingestId()));
        if (!start.read()) {
            write(start, read(start));
        }
        return publisher.results(actor, command);
    }

    /** As {@link #publish} for a call whose author was proven when it was accepted. */
    TestResultsResult publishAccepted(AuthorId author, TestResultsCommand command) {
        if (publisher.resultsReceipt(author, command.operationKey()) instanceof ReceiptService.LoadedReceipt.Found) {
            return publisher.resultsAccepted(author, command);
        }
        Start start = steps.startAccepted(author, ProjectId.of(command.projectId()),
                TestResultsOperation.ingestId(command.ingestId()));
        if (!start.read()) {
            write(start, read(start));
        }
        return publisher.resultsAccepted(author, command);
    }

    /** CI-authenticated variant of {@link #publish}: reads the staged file outside any transaction, then publishes. */
    public TestResultsResult publishAsCi(CiCaller caller, TestResultsCommand command) {
        if (command.ingestId() == null || command.results() != null || command.upload() != null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "results, upload",
                    "ingest_id");
        }
        if (publisher.resultsReceipt(caller.authorId(), command.operationKey()) instanceof ReceiptService.LoadedReceipt.Found) {
            steps.requireCi(caller, ProjectId.of(command.projectId()), Scope.TEST_UPLOAD);
            return publisher.resultsAsCi(caller, command);
        }
        Start start = steps.startAsCi(caller, ProjectId.of(command.projectId()), TestResultsOperation.ingestId(command.ingestId()));
        if (!start.read()) {
            write(start, read(start));
        }
        return publisher.resultsAsCi(caller, command);
    }

    /** What a file holds: the results of its cases, and the code coverage when it has one. */
    private record Content(List<TestRunRepository.CaseResult> results, @Nullable CodeCoverage coverage) {
    }

    /** Reads the file and resolves its cases; a file that is refused fails its run and is reported with its problem. */
    private Content read(Start start) {
        List<TestRecord.CoverageLine> coverage = new ArrayList<>(1);
        try {
            List<TestRunRepository.CaseResult> results = steps.resolve(start.run(), parse(start.file(), coverage));
            return new Content(results, coverage.isEmpty() ? null : coverage.getFirst().coverage());
        } catch (IngestFormatException refused) {
            steps.fail(start, refused.problem(), refused.line());
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_FILE_INVALID, refused.problem().name(),
                    Long.toString(refused.line()));
        }
    }

    private List<TestRecord.ResultLine> parse(TestIngestRepository.Ingest file, List<TestRecord.CoverageLine> coverage) {
        List<TestRecord.ResultLine> lines = new ArrayList<>();
        IngestFileReader.read(store, steps.chunks(file.id()), file, opened -> {
            if (file.format() == TestIngestFormat.JUNIT_XML) {
                if (opened.syntax() != TestFileSyntax.JUNIT_XML) {
                    throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
                }
                XmlCaseMerger merger = mergers.get();
                merger.startFile();
                JUnitXmlReader.read(opened.content(), merger::add);
                lines.addAll(merger.results());
            } else {
                if (opened.syntax() != TestFileSyntax.NDJSON) {
                    throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
                }
                TestNdjsonReader.read(opened.content(), found -> {
                    switch (found) {
                        case TestRecord.ResultLine result -> lines.add(result);
                        case TestRecord.CoverageLine measured -> coverage.add(measured);
                        case TestRecord.TestLine t -> throw new IngestFormatException(IngestProblem.NOT_RESULTS, t.line());
                        case TestRecord.Header _ -> {
                            // the reader put the variant of the header into the parts; the rest is not kept
                        }
                    }
                });
            }
        });
        if (lines.isEmpty()) {
            throw new IngestFormatException(IngestProblem.NO_RESULTS, 1);
        }
        return lines;
    }

    /**
     * Writes the results in shards, each in a transaction of its own, then seals the run. The shards are planned first: shards
     * that an earlier call wrote another way (another size of a shard, another reader) are never deleted, so the run is given up
     * and the call refused, and a new run key starts again.
     */
    private void write(Start start, Content content) {
        List<TestRunRepository.CaseResult> results = content.results();
        int size = limits.shardRows();
        int count = (results.size() + size - 1) / size;
        List<List<TestRunRepository.CaseResult>> shards = new ArrayList<>(count);
        List<TestRunRepository.Shard> planned = new ArrayList<>(count);
        for (int no = 1; no <= count; no++) {
            List<TestRunRepository.CaseResult> shard = List.copyOf(
                    results.subList((no - 1) * size, Math.min(no * size, results.size())));
            shards.add(shard);
            planned.add(new TestRunRepository.Shard(no, TestResultRows.shardDigest(shard), shard.size()));
        }
        if (!steps.shardsFit(start, planned)) {
            steps.giveUp(start);
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("test_run", start.run().id()));
        }
        for (int i = 0; i < count; i++) {
            steps.writeShard(start, planned.get(i), shards.get(i));
        }
        steps.seal(start, count, content.coverage());
    }
}
