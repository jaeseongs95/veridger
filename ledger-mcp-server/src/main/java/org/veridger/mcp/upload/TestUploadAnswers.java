// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.time.Clock;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.write.TestJobs;
import org.veridger.application.write.WriteResult;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunState;
import org.veridger.mcp.tool.WriteOutputs;

/**
 * The answer of {@code ledger_test_results} with the file of its run, and of {@code ledger_test_sync} with the file of its
 * manifest: while the file is staged (and the run, for a file of results, is open) it carries a ticket for
 * {@code /tests/ingest-chunk}, the address of this server and the size of a chunk; otherwise only where the file stands. The
 * ticket holds until the staged file is given up, never past it, whenever the answer is given. A server that does not take
 * files gives no ticket.
 */
@Component
@RequiredArgsConstructor
public class TestUploadAnswers {

    private final ObjectProvider<TestIngestTickets> tickets;
    private final ObjectProvider<AttachmentTransferProperties> transfer;
    private final Clock clock;

    /** The answer of the results that were recorded, or where the work stands that the server does by itself. */
    public WriteOutputs.TestResultsRecorded recorded(TestJobs.Outcome<WriteResult.TestResultsResult> outcome) {
        return outcome.either(this::answer, WriteOutputs::testResultsWaiting);
    }

    /** The answer of the sync, or where the work stands that the server does by itself. */
    public WriteOutputs.TestSynced synced(TestJobs.Outcome<WriteResult.TestSyncResult> outcome) {
        return outcome.either(this::answer, WriteOutputs::testSyncing);
    }

    public WriteOutputs.TestResultsRecorded answer(WriteResult.TestResultsResult recorded) {
        WriteResult.TestResultsResult.Upload file = recorded.upload();
        return WriteOutputs.testResultsRecorded(recorded, file == null ? null
                : upload(recorded.author(), file, Objects.equals(recorded.state(), TestRunState.OPEN.name())));
    }

    /** A sync of a plan of test cases, with the file of its manifest and, while that file is staged, its ticket. */
    public WriteOutputs.TestSynced answer(WriteResult.TestSyncResult synced) {
        WriteResult.TestResultsResult.Upload file = synced.upload();
        return WriteOutputs.testSynced(synced, file == null ? null : upload(synced.author(), file, true));
    }

    /** The file as the answer names it; the ticket only while the file is staged, waits ({@code waiting}) and is not due. */
    private WriteOutputs.TestUpload upload(String author, WriteResult.TestResultsResult.Upload file, boolean waiting) {
        TestIngestTickets issuer = tickets.getIfAvailable();
        boolean open = issuer != null && waiting && Objects.equals(file.state(), TestIngestState.STAGED.name())
                && file.stagedUntil() != null && file.stagedUntil().isAfter(clock.instant());
        if (!open) {
            return new WriteOutputs.TestUpload(file.ingestId(), file.size(), file.sha256(), file.format(), file.received(),
                    file.state(), null, null, null, null);
        }
        TestIngestTickets.Ticket ticket = issuer.issue(author, file.ingestId(), file.size(), file.sha256(), file.stagedUntil());
        AttachmentTransferProperties settings = transfer.getIfAvailable();
        return new WriteOutputs.TestUpload(file.ingestId(), file.size(), file.sha256(), file.format(), file.received(),
                file.state(), ticket.value(), ticket.expiresAt(), settings == null ? null : settings.url(),
                AttachmentProperties.CHUNK_BYTES);
    }
}
