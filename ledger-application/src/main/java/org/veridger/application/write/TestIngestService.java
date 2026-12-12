// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.JUnitXmlReader;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.XmlCaseMerger;
import org.veridger.application.write.TestIngestSteps.Start;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.springframework.stereotype.Component;

/**
 * Publishes a run whose results came as a file. The file is read outside any transaction, one chunk at a time; its cases are
 * resolved against the revision of the plan the run is bound to; its results are written in shards, each in a short transaction
 * of its own, and the run is sealed. A short transaction of {@link TestResultsOperation} then publishes it. A file that cannot be
 * read publishes nothing: the run is FAILED_IMPORT and the file FAILED with the problem and its line, never with its content.
 *
 * It opens no transaction: each database step is one of {@link TestIngestSteps}.
 *
 * <p>Calling it again goes on where it stopped: a shard that is written already is not written again, a sealed run is only
 * published, and a published run answers the same.
 */
@Component
@ConditionalOnAttachments
public class TestIngestService {

    private final TestIngestSteps steps;
    private final TestIngestStore store;
    private final TestIngestProperties limits;
    private final TestSyncService publisher;

    public TestIngestService(TestIngestSteps steps, TestIngestStore store, TestIngestProperties limits,
            TestSyncService publisher) {
        this.steps = steps;
        this.store = store;
        this.limits = limits;
        this.publisher = publisher;
    }

    /** Reads the file of {@code command.ingestId()} into its run if it was not read yet, then publishes the run. */
    public TestResultsResult publish(String actor, TestResultsCommand command) {
        if (command.ingestId() == null || command.results() != null || command.upload() != null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "results, upload",
                    "ingest_id");
        }
        Start start = steps.start(actor, command.operationKey(), ProjectId.of(command.projectId()),
                command.ingestId().strip());
        if (!start.read()) {
            write(start, read(start));
        }
        return publisher.results(actor, command);
    }

    /** Reads the file and resolves its cases; a file that is refused fails its run and is reported with its problem. */
    private List<TestRunRepository.Result> read(Start start) {
        String head = steps.head(start.run());
        if (!Objects.equals(head, start.run().planRevId())) {
            steps.abandon(start);
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_RUN_STALE, Objects.toString(head, ""));
        }
        try {
            return steps.resolve(start.run(), parse(start.file()));
        } catch (IngestFormatException refused) {
            steps.fail(start, refused.problem(), refused.line());
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_FILE_INVALID, refused.problem().name(),
                    Long.toString(refused.line()));
        }
    }

    private List<TestRecord.ResultLine> parse(TestIngestRepository.Ingest file) {
        List<TestIngestStore.Stored> chunks = steps.chunks(file.id()).stream().map(c -> new TestIngestStore.Stored(c.storageKey(), c.keyId())).toList();
        MessageDigest digest = sha256();
        List<TestRecord.ResultLine> lines = new ArrayList<>();
        try (InputStream raw = store.open(chunks); DigestInputStream counted = new DigestInputStream(raw, digest);
                TestFileInput.Opened opened = TestFileInput.open(counted, file.byteSize())) {
            if (file.format() == TestIngestFormat.JUNIT_XML) {
                if (opened.syntax() != TestFileSyntax.JUNIT_XML) {
                    throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
                }
                XmlCaseMerger merger = new XmlCaseMerger();
                JUnitXmlReader.read(opened.content(), merger::add);
                lines.addAll(merger.results());
            } else {
                if (opened.syntax() != TestFileSyntax.NDJSON) {
                    throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
                }
                TestNdjsonReader.read(opened.content(), found -> {
                    switch (found) {
                        case TestRecord.ResultLine result -> lines.add(result);
                        case TestRecord.CaseLine c -> throw new IngestFormatException(IngestProblem.NOT_RESULTS, c.line());
                        case TestRecord.Header h -> {
                            // the header names the tool that wrote the file; it holds nothing to keep
                        }
                    }
                });
            }
            counted.transferTo(OutputStream.nullOutputStream());
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        if (!Objects.equals(HexFormat.of().formatHex(digest.digest()), file.fileSha256())) {
            throw new IngestFormatException(IngestProblem.HASH_MISMATCH, 0);
        }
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
    private void write(Start start, List<TestRunRepository.Result> results) {
        int size = limits.shardRows();
        int count = (results.size() + size - 1) / size;
        List<List<TestRunRepository.Result>> shards = new ArrayList<>(count);
        List<TestRunRepository.Shard> planned = new ArrayList<>(count);
        for (int no = 1; no <= count; no++) {
            List<TestRunRepository.Result> shard = new ArrayList<>(size);
            for (TestRunRepository.Result r : results.subList((no - 1) * size, Math.min(no * size, results.size()))) {
                shard.add(new TestRunRepository.Result(r.caseId(), no, r.outcome(), r.flaky(), r.attempts(), r.durationMs(),
                        r.message()));
            }
            shards.add(shard);
            planned.add(new TestRunRepository.Shard(no, digest(shard), shard.size()));
        }
        if (!steps.shardsFit(start, planned)) {
            steps.giveUp(start);
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("test_run", start.run().id()));
        }
        for (int i = 0; i < count; i++) {
            steps.writeShard(start, planned.get(i), shards.get(i));
        }
        steps.seal(start, count);
    }

    private static String digest(List<TestRunRepository.Result> shard) {
        StringBuilder text = new StringBuilder();
        for (TestRunRepository.Result r : shard) {
            text.append(r.caseId()).append('\u0000').append(r.outcome().name()).append('\u0000')
                    .append(r.flaky() ? '1' : '0').append('\u0000').append(r.attempts()).append('\u0000')
                    .append(Objects.toString(r.durationMs(), "")).append('\u0000')
                    .append(Objects.toString(r.message(), "")).append('\n');
        }
        return Sha256.ofText(text.toString()).hex();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
