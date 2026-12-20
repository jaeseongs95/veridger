// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.write.TestIngestSteps.ManifestStart;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Component;

/**
 * Syncs the test cases of a project (and their links to the target milestones) from a manifest that came as a file. The file is
 * read outside any transaction, one chunk at a time, and its cases are handed to {@link TestSyncOperation}, which syncs the
 * catalog and marks the file PARSED in one short transaction. A file that cannot be read syncs nothing: it is FAILED with the
 * problem and its line, never with its content. It opens no transaction itself: each database step is one of
 * {@link TestIngestSteps} or of the sync.
 *
 * <p>Calling it again with a file that was read reads it again and syncs it again, as the same manifest written inline does:
 * nothing changes, so every count of a change is zero and no history row is written. A call with the same operation key
 * answers as before.
 */
@Component
@ConditionalOnAttachments
public class TestManifestService {

    private final TestIngestSteps steps;
    private final TestIngestStore store;
    private final TestSyncService publisher;

    TestManifestService(TestIngestSteps steps, TestIngestStore store, TestSyncService publisher) {
        this.steps = steps;
        this.store = store;
        this.publisher = publisher;
    }

    /** Reads the file of {@code command.ingestId()} and syncs the plan of its milestone from the cases it holds. */
    public TestSyncResult sync(String actor, TestSyncCommand command) {
        if (command.ingestId() == null || command.cases() != null || command.upload() != null) {
            throw ValidationException.invalid("cases", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "cases, upload", "ingest_id");
        }
        ManifestStart start = steps.startManifest(actor, command.operationKey(), ProjectId.of(command.projectId()),
                command.ingestId().strip());
        List<TestSyncCommand.CaseInput> cases;
        try {
            cases = parse(start);
        } catch (IngestFormatException refused) {
            steps.failManifest(start, refused.problem(), refused.line());
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_FILE_INVALID, refused.problem().name(),
                    Long.toString(refused.line()));
        }
        return syncParsed(start, () -> publisher.sync(actor, command.withFileCases(cases)));
    }

    /** CI-authenticated variant of {@link #sync}: requires {@code test_sync} on a live OIDC exchange credential. */
    public TestSyncResult syncAsCi(CiCaller caller, TestSyncCommand command) {
        if (command.ingestId() == null || command.cases() != null || command.upload() != null) {
            throw ValidationException.invalid("cases", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "cases, upload",
                    "ingest_id");
        }
        ManifestStart start = steps.startManifestAsCi(caller, ProjectId.of(command.projectId()),
                command.ingestId().strip());
        List<TestSyncCommand.CaseInput> cases;
        try {
            cases = parse(start);
        } catch (IngestFormatException refused) {
            steps.failManifest(start, refused.problem(), refused.line());
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_FILE_INVALID, refused.problem().name(),
                    Long.toString(refused.line()));
        }
        return syncParsed(start, () -> publisher.syncAsCi(caller, command.withFileCases(cases)));
    }

    /**
     * Runs the transactional sync against parsed file cases; when the immutable staged file is rejected for its own case
     * content (for example an unknown or immutable {@code kind}, a duplicate key, or an anti-gaming refusal), marks the staged
     * ingest {@code FAILED} in an independent transaction so the project staging slot is released immediately instead of
     * staying blocked until {@code abandon-after}.
     */
    private TestSyncResult syncParsed(ManifestStart start, Supplier<TestSyncResult> action) {
        try {
            return action.get();
        } catch (ValidationException refused) {
            if (isManifestContentFailure(refused)) {
                steps.failManifest(start, IngestProblem.BAD_FIELD, 0);
            }
            throw refused;
        } catch (ConflictException refused) {
            if (refused.code() == ConflictCode.DUPLICATE_KEY) {
                steps.failManifest(start, IngestProblem.KEY_TWICE, 0);
            }
            throw refused;
        }
    }

    private static boolean isManifestContentFailure(ValidationException refused) {
        return refused.issues().stream().anyMatch(issue -> issue.path().startsWith("cases[")
                || issue.reason() == ValidationReason.TEST_CASE_UNMET_PROTECTED
                || issue.reason() == ValidationReason.TEST_SCOPE_REDUCED);
    }

    private List<TestSyncCommand.CaseInput> parse(ManifestStart start) {
        List<TestSyncCommand.CaseInput> cases = new ArrayList<>();
        IngestFileReader.read(store, steps.chunks(start.file().id()), start.file(), opened -> {
            if (opened.syntax() != TestFileSyntax.NDJSON) {
                throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
            }
            TestNdjsonReader.read(opened.content(), found -> {
                switch (found) {
                    case TestRecord.CaseLine c -> cases.add(new TestSyncCommand.CaseInput(c.caseKind(),
                            c.testRef().value(), c.title(), c.purpose(), c.preconditions(), c.steps(),
                            c.expectedResult(), c.priority() == null ? null : c.priority().token(), c.framework(),
                            c.path(), c.tags().isEmpty() ? null : c.tags(), c.disabled()));
                    case TestRecord.ResultLine r -> throw new IngestFormatException(IngestProblem.NOT_MANIFEST, r.line());
                    case TestRecord.Header h -> {
                        // the header names the tool that wrote the file; it holds nothing to keep
                    }
                }
            });
        });
        if (cases.isEmpty()) {
            throw new IngestFormatException(IngestProblem.NO_CASES, 1);
        }
        return cases;
    }
}
