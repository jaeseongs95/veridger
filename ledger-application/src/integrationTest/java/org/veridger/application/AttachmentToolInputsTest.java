// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.testing.Refusals.refusal;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentFlow.DownloadMetadata;
import org.veridger.application.attachment.AttachmentFlow.TicketedRead;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.Page;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.Uploads;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;

/**
 * {@link AttachmentFlow} makes the checks that the attachment tools made themselves, so a tool calls it once (ARC-021): a
 * missing sequence, the two ids of a status call, the default file of a download, the order of the checks of a read with a
 * ticket.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentToolInputsTest {

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8079")
    @Test
    @DisplayName("a chunk from the fields of a call needs its sequence (REQUIRED at sequence, before the upload is looked at) and is received as the chunk record is")
    void chunkNeedsItsSequence(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(300, 21);
        String uploadId = flow.begin(actor, Uploads.begin(body)).files().getFirst().uploadId();

        LedgerException missing = Expect.failure(() -> flow.chunk(actor, "no-such-upload", null, null, "bad"),
                ValidationCode.VALIDATION_FAILED);

        assertThat(Expect.firstIssue(missing).path()).isEqualTo("sequence");
        assertThat(Expect.firstIssue(missing).reason()).isEqualTo(ValidationReason.REQUIRED);
        Uploads.assertReceivedOnce(() -> flow.chunk(actor, uploadId, 0L, base64(body), Uploads.sha(body)), 300L);
        Expect.refused(() -> flow.chunk(actor, uploadId, 1L, base64(body), "bad-sha"), "chunkSha256",
                ValidationReason.MUST_BE_LOWER_CASE_HEX, "64");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8080")
    @Test
    @DisplayName("a status call names exactly one of uploadId and attachmentId: none, both, or an empty one beside a named one are refused at uploadId; one of them answers")
    void statusNamesExactlyOneId(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(120, 22);
        Begun begun = Uploads.sendAll(flow, actor, body, 120);
        String uploadId = begun.files().getFirst().uploadId();
        String attachmentId = begun.attachmentId();

        for (@Nullable String[] ids : new @Nullable String[][] {{null, null}, {uploadId, attachmentId}, {"", attachmentId},
                {uploadId, ""}, {null, ""}, {"", null}}) {
            LedgerException refused = Expect.failure(() -> flow.status(actor, ids[0], ids[1]),
                    ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(refused).path()).isEqualTo("uploadId");
            assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
        }
        Status upload = flow.status(actor, uploadId, null);
        assertThat(upload.kind()).isEqualTo("upload");
        assertThat(upload.uploadId()).isEqualTo(uploadId);
        flow.finish(actor, attachmentId);
        Status attachment = flow.status(actor, null, attachmentId);
        assertThat(attachment.kind()).isEqualTo("attachment");
        assertThat(attachment.attachmentId()).isEqualTo(attachmentId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8081")
    @Test
    @DisplayName("a download request without seq is for the first file (0) and answers what the request for seq 0 answers; seq 1 is the second file; a file that is not there is not found")
    void aMissingSeqIsTheFirstFile(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] one = Uploads.body(50, 23);
        byte[] two = Uploads.body(70, 24);
        Begun begun = flow.begin(actor, Uploads.beginBundle(Scenario.uuid(), List.of(
                Uploads.beginFile("first.md", "text/markdown", one),
                Uploads.beginFile("second.md", "text/markdown", two))));
        Uploads.send(flow, actor, begun.files().get(0).uploadId(), 0, one);
        Uploads.send(flow, actor, begun.files().get(1).uploadId(), 0, two);
        String attachmentId = flow.finish(actor, begun.attachmentId()).attachmentId();

        DownloadMetadata first = flow.requestDownload(actor, attachmentId, null);

        assertThat(first).isEqualTo(flow.downloadMetadata(actor, attachmentId, 0));
        assertThat(first).isEqualTo(flow.requestDownload(actor, attachmentId, 0));
        assertThat(first.reader()).isEqualTo(AuthorId.of(actor));
        assertThat(first.file().seq()).isZero();
        assertThat(first.file().fileName()).isEqualTo("first.md");
        DownloadMetadata second = flow.requestDownload(actor, attachmentId, 1);
        assertThat(second.file().seq()).isEqualTo(1);
        assertThat(second.file().fileName()).isEqualTo("second.md");
        assertThat(second.file().size()).isEqualTo(70L);
        Expect.fails(() -> flow.requestDownload(actor, attachmentId, 5), LookupCode.ARTIFACT_NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8082")
    @Test
    @DisplayName("a read with a ticket asks the ticket first (its failure is the failure of the call), then checks offsetBytes, then reads as the claims say; a missing maxBytes is a whole chunk")
    void aReadWithATicketChecksInOrder(Scenario s) {
        String actor = s.actorWith("issue");
        String other = s.actorWith("task");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(300, 25);
        Finished finished = Uploads.upload(flow, actor, body);
        String attachmentId = finished.attachmentId();
        AtomicInteger asked = new AtomicInteger();
        Supplier<TicketedRead> ticket = () -> {
            asked.incrementAndGet();
            return new TicketedRead(actor, attachmentId, 0);
        };

        LedgerException noOffset = Expect.failure(() -> flow.readWithTicket(null, 10, ticket),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(noOffset).path()).isEqualTo("offsetBytes");
        assertThat(Expect.firstIssue(noOffset).reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(asked.get()).isEqualTo(1);
        // who holds no live ticket learns nothing of what else is wrong with the call
        Expect.refused(() -> flow.readWithTicket(null, 10, () -> {
            throw ValidationException.invalid("downloadTicket", ValidationReason.MUST_MATCH, "a live download ticket");
        }), "downloadTicket", ValidationReason.MUST_MATCH, "a live download ticket");

        LedgerException notLive = Expect.failure(() -> flow.readWithTicket(0L, null, () -> {
            throw ValidationException.invalid("downloadTicket", ValidationReason.MUST_MATCH, "a live download ticket");
        }), ValidationCode.VALIDATION_FAILED);
        assertThat(notLive).satisfies(refusal("downloadTicket", ValidationReason.MUST_MATCH, "a live download ticket"));

        Page whole = flow.readWithTicket(0L, null, ticket);
        assertThat(asked.get()).isEqualTo(2);
        assertThat(whole.data()).isEqualTo(body);
        assertThat(whole.totalBytes()).isEqualTo(300L);
        assertThat(whole.attachmentId()).isEqualTo(attachmentId);
        assertThat(whole.fileName()).isEqualTo(Uploads.NAME);
        Page part = flow.readWithTicket(100L, 50, ticket);
        assertThat(part.data()).isEqualTo(Arrays.copyOfRange(body, 100, 150));
        assertThat(part.offsetBytes()).isEqualTo(100L);
        assertThat(part).isEqualTo(flow.read(AuthorId.of(actor), attachmentId, 0, 100L, 50));

        Expect.refused(() -> flow.readWithTicket(-1L, 10, ticket), "offsetBytes", ValidationReason.MUST_NOT_BE_NEGATIVE);
        Expect.refused(() -> flow.readWithTicket(0L, 0, ticket), "maxBytes", ValidationReason.OUT_OF_RANGE, "1",
                String.valueOf(AttachmentProperties.CHUNK_BYTES));
        Expect.fails(() -> flow.readWithTicket(0L, 10, () -> new TicketedRead(other, attachmentId, 0)),
                LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> flow.readWithTicket(0L, 10, () -> new TicketedRead(actor, attachmentId, 1)),
                LookupCode.ARTIFACT_NOT_FOUND);
    }
}
