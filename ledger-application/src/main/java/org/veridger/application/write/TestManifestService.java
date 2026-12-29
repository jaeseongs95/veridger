// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.TestFileSyntax;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.application.write.TestIngestSteps.ManifestStart;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Component;

/**
 * Syncs the tests of a suite (and links their cases to the target milestones) from a manifest that came as a file. The file is
 * read outside any transaction, one chunk at a time, and its tests are handed to {@link TestSyncOperation}, which syncs them
 * and marks the file PARSED in one short transaction. A file that cannot be read syncs nothing: it is FAILED with the
 * problem and its line, never with its content. It opens no transaction itself: each database step is one of
 * {@link TestIngestSteps} or of the sync.
 *
 * <p>Calling it again with a file that was read reads it again and syncs it again, as the same manifest written inline does:
 * nothing changes, so every count of a change is zero and no history row is written. A call with the same operation key
 * answers as before.
 */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestManifestService {

    private final TestIngestSteps steps;
    private final TestIngestStore store;
    private final TestSyncService publisher;

    /** Reads the file of {@code command.ingestId()} and syncs the suite from the tests it holds. */
    public TestSyncResult sync(@Nullable String actor, TestSyncCommand command) {
        String ingestId = ingestId(command);
        Optional<TestSyncCommand> answered = answered(
                publisher.syncReceipt(actor, command.operationKey(), command.projectId()), command);
        if (answered.isPresent()) {
            return publisher.sync(actor, answered.orElseThrow());
        }
        ManifestStart start = steps.startManifest(actor, command.operationKey(), ProjectId.of(command.projectId()), ingestId);
        TestSyncCommand.FileTests file = testsOf(start);
        return syncParsed(start, () -> publisher.sync(actor, command.withFile(file)));
    }

    /** As {@link #sync} for a call whose author was proven when it was accepted. */
    TestSyncResult syncAccepted(AuthorId author, TestSyncCommand command) {
        String ingestId = ingestId(command);
        Optional<TestSyncCommand> answered = answered(publisher.syncReceipt(author, command.operationKey()), command);
        if (answered.isPresent()) {
            return publisher.syncAccepted(author, answered.orElseThrow());
        }
        ManifestStart start = steps.startManifestAccepted(author, ProjectId.of(command.projectId()), ingestId);
        TestSyncCommand.FileTests file = testsOf(start);
        return syncParsed(start, () -> publisher.syncAccepted(author, command.withFile(file)));
    }

    /** CI-authenticated variant of {@link #sync}: requires {@code test_sync} on a live OIDC exchange credential. */
    public TestSyncResult syncAsCi(CiCaller caller, TestSyncCommand command) {
        String ingestId = ingestId(command);
        Optional<TestSyncCommand> answered = answered(publisher.syncReceipt(caller.authorId(), command.operationKey()), command);
        if (answered.isPresent()) {
            steps.requireCi(caller, ProjectId.of(command.projectId()), Scope.TEST_SYNC);
            return publisher.syncAsCi(caller, answered.orElseThrow());
        }
        ManifestStart start = steps.startManifestAsCi(caller, ProjectId.of(command.projectId()), ingestId);
        TestSyncCommand.FileTests file = testsOf(start);
        return syncParsed(start, () -> publisher.syncAsCi(caller, command.withFile(file)));
    }

    /**
     * The call of a key that is answered already, as the write takes it without the file, which need not be there any more: the
     * write then answers it again, or refuses it as another request under the key, and nothing of a file is read or written. None
     * for a key without a receipt, and for a receipt that an earlier release kept of this file without the digest of its tests:
     * then the file is read.
     */
    private Optional<TestSyncCommand> answered(ReceiptService.@Nullable LoadedReceipt earlier, TestSyncCommand command) {
        if (!(earlier instanceof ReceiptService.LoadedReceipt.Found)) {
            return Optional.empty();
        }
        TestSyncResult stored = publisher.syncAnswered(earlier).orElse(null);
        String digest = stored == null ? null : stored.manifestSha256();
        if (digest == null && stored != null && stored.suite() != null && stored.upload() != null
                && Objects.equals(stored.upload().ingestId(), command.ingestId())) {
            return Optional.empty();
        }
        // a digest that no list of tests has: another request is refused by it
        return Optional.of(command.withFile(TestSyncCommand.FileTests.answered(Objects.requireNonNullElse(digest, ""))));
    }

    private static String ingestId(TestSyncCommand command) {
        if (command.ingestId() == null || command.tests() != null || command.upload() != null) {
            throw ValidationException.invalid(SuiteTests.FIELD, ValidationReason.MUST_BE_EXACTLY_ONE_OF, "tests, upload",
                    "ingest_id");
        }
        return TestResultsOperation.ingestId(command.ingestId());
    }

    /** The tests of the file; a file that cannot be read is marked FAILED with its problem and line, and refused. */
    private TestSyncCommand.FileTests testsOf(ManifestStart start) {
        try {
            return parse(start);
        } catch (IngestFormatException refused) {
            steps.failManifest(start, refused.problem(), refused.line());
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_FILE_INVALID, refused.problem().name(),
                    Long.toString(refused.line()));
        }
    }

    /**
     * Runs the transactional sync against the tests of the file; when the immutable staged file is rejected for what it holds
     * (for example an unknown kind, a number that is not in the ledger, or the test of an unmet case turned off), marks the
     * staged ingest {@code FAILED} in an independent transaction so the project staging slot is released immediately instead of
     * staying blocked until {@code abandon-after}. A refusal of an argument of the call (such as a closed milestone) says
     * nothing of the file: it stays staged, and a call with other arguments syncs it.
     */
    private TestSyncResult syncParsed(ManifestStart start, Supplier<TestSyncResult> action) {
        try {
            return action.get();
        } catch (ValidationException refused) {
            if (isManifestContentFailure(refused)) {
                steps.failManifest(start, IngestProblem.BAD_FIELD, 0);
            }
            throw refused;
        }
    }

    private static boolean isManifestContentFailure(ValidationException refused) {
        return refused.issues().stream().anyMatch(issue -> Objects.equals(issue.path(), SuiteTests.FIELD)
                || issue.path().startsWith(SuiteTests.FIELD + "["));
    }

    private TestSyncCommand.FileTests parse(ManifestStart start) {
        List<TestSyncCommand.TestInput> tests = new ArrayList<>();
        List<String> suites = new ArrayList<>(1);
        IngestFileReader.read(store, steps.chunks(start.file().id()), start.file(), opened -> {
            if (opened.syntax() != TestFileSyntax.NDJSON) {
                throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
            }
            TestNdjsonReader.read(opened.content(), found -> {
                switch (found) {
                    case TestRecord.TestLine t -> tests.add(new TestSyncCommand.TestInput(t.name(), t.caseKind(),
                            t.caseIds(), t.framework(), t.path(), t.disabled()));
                    case TestRecord.ResultLine r -> throw new IngestFormatException(IngestProblem.NOT_MANIFEST, r.line());
                    case TestRecord.CoverageLine c -> throw new IngestFormatException(IngestProblem.NOT_MANIFEST, c.line());
                    case TestRecord.Header header -> suites.add(header.suite());
                }
            });
        });
        if (tests.isEmpty()) {
            throw new IngestFormatException(IngestProblem.NO_CASES, 1);
        }
        return new TestSyncCommand.FileTests(suites.getFirst(), tests, null);
    }
}
