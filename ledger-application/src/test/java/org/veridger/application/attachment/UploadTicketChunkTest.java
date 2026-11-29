// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;

/**
 * The chunks of a transfer that carries a signed upload ticket (design: the ticket names the author, the upload and the
 * declared size and SHA-256) are received for that author only, and the author's live grant is checked on every call.
 */
@AttachmentContext
class UploadTicketChunkTest {

    private static final byte[] BODY = "ticket transfer evidence".getBytes(StandardCharsets.UTF_8);

    private static Begin command() {
        return new Begin(Scenario.uuid(), List.of(new BeginFile("ticket.bin", "application/octet-stream", BODY.length,
                Sha256.ofBytes(BODY).hex())), "evidence");
    }

    private static TicketBinding binding(Begun begun) {
        var file = begun.files().getFirst();
        return new TicketBinding(begun.attachmentId(), file.size(), file.sha256());
    }

    private static Begun begin(AttachmentFlow flow, String actor) {
        return flow.begin(actor, command());
    }

    @Test
    @DisplayName("begin names the owner and the declared size and SHA-256 of every file the upload ticket is bound to")
    void beginNamesWhatTheTicketIsBoundTo(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String author = s.actorWith("issue");
        Begin command = command();
        Begun begun = flow.begin(author, command);

        assertThat(begun.owner()).isEqualTo(AuthorId.of(author).value());
        assertThat(begun.files()).singleElement().satisfies(file -> {
            assertThat(file.size()).isEqualTo(BODY.length);
            assertThat(file.sha256()).isEqualTo(Sha256.ofBytes(BODY).hex());
        });
        assertThat(flow.begin(author, command)).isEqualTo(begun);
    }

    @Test
    @DisplayName("a ticket chunk is received for the owner, repeated chunks are idempotent and the file seals")
    void theOwnerUploadsThroughTheTicketPath(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String author = s.actorWith("issue");
        Begun begun = begin(flow, author);
        AuthorId owner = AuthorId.of(begun.owner());
        String uploadId = begun.files().getFirst().uploadId();
        String sha = Sha256.ofBytes(BODY).hex();

        var first = flow.ticketChunk(owner, binding(begun), uploadId, 0, BODY, sha);
        assertThat(first.received()).isEqualTo(BODY.length);
        assertThat(flow.ticketChunk(owner, binding(begun), uploadId, 0, BODY, sha)).isEqualTo(first);

        var status = flow.ticketUploadStatus(owner, binding(begun), uploadId);
        assertThat(status.received()).isEqualTo(BODY.length);
        assertThat(status.sequence()).isEqualTo(1L);
        assertThat(status.attachmentId()).isEqualTo(begun.attachmentId());
        assertThat(flow.finish(author, begun.attachmentId()).files()).hasSize(1);
    }

    @Test
    @DisplayName("an author that does not own the upload gets ARTIFACT_NOT_FOUND, never a hint that it exists")
    void anotherAuthorCannotUseSomeoneElsesUpload(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        Begun begun = begin(flow, s.actorWith("issue"));
        String stranger = s.actorWith("issue");
        String uploadId = begun.files().getFirst().uploadId();
        String sha = Sha256.ofBytes(BODY).hex();

        Expect.failure(() -> flow.ticketChunk(AuthorId.of(stranger), binding(begun), uploadId, 0, BODY, sha),
                LookupCode.ARTIFACT_NOT_FOUND);
        Expect.failure(() -> flow.ticketUploadStatus(AuthorId.of(stranger), binding(begun), uploadId), LookupCode.ARTIFACT_NOT_FOUND);
    }

    @Test
    @DisplayName("the chunk checks still apply on the ticket path: hash mismatch, order, and the live grant of the author")
    void theChecksOfTheUploadStillApply(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String author = s.actorWith("issue");
        Begun begun = begin(flow, author);
        AuthorId owner = AuthorId.of(begun.owner());
        String uploadId = begun.files().getFirst().uploadId();
        String sha = Sha256.ofBytes(BODY).hex();

        Expect.failure(() -> flow.ticketChunk(owner, binding(begun), uploadId, 0, BODY, Sha256.ofBytes(new byte[] {1}).hex()),
                ConflictCode.CHUNK_HASH_MISMATCH);
        Expect.failure(() -> flow.ticketChunk(owner, binding(begun), uploadId, 3, BODY, sha), ConflictCode.ARTIFACT_CHUNK_CONFLICT);

        s.bean(GrantService.class).revoke(new RevokeCommand(author, s.projectId(), null), TestOwners.OWNER);
        Expect.failure(() -> flow.ticketChunk(owner, binding(begun), uploadId, 0, BODY, sha), TrustCode.SESSION_NOT_GRANTED);
        Expect.failure(() -> flow.ticketUploadStatus(owner, binding(begun), uploadId), TrustCode.SESSION_NOT_GRANTED);
    }

    @Test
    @DisplayName("a ticket whose attachment, size or SHA-256 is not what the upload declares finds no upload, so what the docs promise is checked")
    void theTicketBindingIsCheckedAgainstTheUploadRow(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String author = s.actorWith("issue");
        Begun begun = begin(flow, author);
        AuthorId owner = AuthorId.of(begun.owner());
        String uploadId = begun.files().getFirst().uploadId();
        String sha = Sha256.ofBytes(BODY).hex();
        var good = binding(begun);

        for (TicketBinding wrong : List.of(new TicketBinding(Scenario.uuid(), good.size(), good.sha256()),
                new TicketBinding(good.attachmentId(), good.size() + 1, good.sha256()),
                new TicketBinding(good.attachmentId(), good.size(), Sha256.ofBytes(new byte[] {9}).hex()))) {
            Expect.failure(() -> flow.ticketChunk(owner, wrong, uploadId, 0, BODY, sha), LookupCode.ARTIFACT_NOT_FOUND);
            Expect.failure(() -> flow.ticketUploadStatus(owner, wrong, uploadId), LookupCode.ARTIFACT_NOT_FOUND);
        }
        assertThat(flow.ticketUploadStatus(owner, good, uploadId).received()).isZero();
    }
}
