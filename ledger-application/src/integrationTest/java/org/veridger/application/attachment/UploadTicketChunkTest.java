// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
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
@VeridgerKind("INT")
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

    /** An upload that an author with a grant began, used through its ticket: by default as the owner and with the right binding. */
    private record Ticketed(AttachmentFlow flow, String author, Begun begun) {

        static Ticketed begin(Scenario s) {
            AttachmentFlow flow = s.bean(AttachmentFlow.class);
            String author = s.actorWith("issue");
            return new Ticketed(flow, author, flow.begin(author, command()));
        }

        AuthorId owner() {
            return AuthorId.of(begun.owner());
        }

        String uploadId() {
            return begun.files().getFirst().uploadId();
        }

        Received chunk(AuthorId actor, TicketBinding ticket) {
            return flow.ticketChunk(actor, ticket, uploadId(), 0, BODY, Sha256.ofBytes(BODY).hex());
        }

        Received chunk() {
            return chunk(owner(), binding(begun));
        }

        Status status(AuthorId actor, TicketBinding ticket) {
            return flow.ticketUploadStatus(actor, ticket, uploadId());
        }

        Status status() {
            return status(owner(), binding(begun));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8866")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8867")
    @Test
    @DisplayName("a ticket chunk is received for the owner, repeated chunks are idempotent and the file seals")
    void theOwnerUploadsThroughTheTicketPath(Scenario s) {
        Ticketed upload = Ticketed.begin(s);
        String attachmentId = upload.begun().attachmentId();

        Received first = upload.chunk();
        assertThat(first.received()).isEqualTo(BODY.length);
        assertThat(upload.chunk()).isEqualTo(first);

        Status status = upload.status();
        assertThat(status.received()).isEqualTo(BODY.length);
        assertThat(status.sequence()).isEqualTo(1L);
        assertThat(status.attachmentId()).isEqualTo(attachmentId);
        assertThat(upload.flow().finish(upload.author(), attachmentId).files()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8868")
    @Test
    @DisplayName("an author that does not own the upload gets ARTIFACT_NOT_FOUND, never a hint that it exists")
    void anotherAuthorCannotUseSomeoneElsesUpload(Scenario s) {
        Ticketed upload = Ticketed.begin(s);
        AuthorId stranger = AuthorId.of(s.actorWith("issue"));

        Expect.fails(() -> upload.chunk(stranger, binding(upload.begun())), LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> upload.status(stranger, binding(upload.begun())), LookupCode.ARTIFACT_NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8869")
    @Test
    @DisplayName("the chunk checks still apply on the ticket path: hash mismatch, order, and the live grant of the author")
    void theChecksOfTheUploadStillApply(Scenario s) {
        Ticketed upload = Ticketed.begin(s);
        TicketBinding ticket = binding(upload.begun());

        Expect.fails(() -> upload.flow().ticketChunk(upload.owner(), ticket, upload.uploadId(), 0, BODY,
                Sha256.ofBytes(new byte[] {1}).hex()), ConflictCode.CHUNK_HASH_MISMATCH);
        Expect.fails(() -> upload.flow().ticketChunk(upload.owner(), ticket, upload.uploadId(), 3, BODY,
                Sha256.ofBytes(BODY).hex()), ConflictCode.ARTIFACT_CHUNK_CONFLICT);

        s.bean(GrantService.class).revoke(new RevokeCommand(upload.author(), s.projectId(), null), TestOwners.OWNER);
        Expect.fails(upload::chunk, TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(upload::status, TrustCode.SESSION_NOT_GRANTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8870")
    @Test
    @DisplayName("a ticket whose attachment, size or SHA-256 is not what the upload declares finds no upload, so what the docs promise is checked")
    void theTicketBindingIsCheckedAgainstTheUploadRow(Scenario s) {
        Ticketed upload = Ticketed.begin(s);
        TicketBinding good = binding(upload.begun());

        for (TicketBinding wrong : List.of(new TicketBinding(Scenario.uuid(), good.size(), good.sha256()),
                new TicketBinding(good.attachmentId(), good.size() + 1, good.sha256()),
                new TicketBinding(good.attachmentId(), good.size(), Sha256.ofBytes(new byte[] {9}).hex()))) {
            Expect.fails(() -> upload.chunk(upload.owner(), wrong), LookupCode.ARTIFACT_NOT_FOUND);
            Expect.fails(() -> upload.status(upload.owner(), wrong), LookupCode.ARTIFACT_NOT_FOUND);
        }
        assertThat(upload.status().received()).isZero();
    }
}
