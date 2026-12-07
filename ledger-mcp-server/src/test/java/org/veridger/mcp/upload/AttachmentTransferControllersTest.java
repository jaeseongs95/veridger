// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.attestation.ProductVersion;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import tools.jackson.databind.json.JsonMapper;

/**
 * The controllers of the file transfers check the signed ticket themselves (the security chain does it first, before the
 * body is read) and map a refusal of the application to a status that carries nothing but a code.
 */
class AttachmentTransferControllersTest {

    /** The version header of a client of this release: these cases are about the ticket, not the version. */
    private static final String VERSION = ProductVersion.current().text();

    private static final String AUTHOR = "claude:example";
    private static final String ATTACHMENT = "fe516cc0-f343-456e-98bf-dfef6fc499c4";
    private static final String UPLOAD = "11111111-2222-3333-4444-555555555555";
    private static final String OTHER_UPLOAD = "99999999-2222-3333-4444-555555555555";
    private static final String SHA = "a".repeat(64);

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), java.time.ZoneOffset.UTC);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AttachmentFlow flow = mock(AttachmentFlow.class);

    @Test
    void anUploadWithoutTheTicketOfThatUploadIsForbiddenBeforeAnythingIsRead() throws Exception {
        AttachmentUploadTickets tickets = new AttachmentUploadTickets(clock, json);
        AttachmentChunkController controller = new AttachmentChunkController(flow, tickets);
        MultipartFile file = mock(MultipartFile.class);
        String ticket = tickets.issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, clock.instant().plusSeconds(60)).value();

        for (String refused : new String[] {null, "garbage", ticket + "x"}) {
            assertThatThrownBy(() -> controller.upload(refused, VERSION, UPLOAD, 0, SHA, file))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
            assertThatThrownBy(() -> controller.progress(refused, VERSION, UPLOAD))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(() -> controller.upload(ticket, VERSION, OTHER_UPLOAD, 0, SHA, file))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> controller.progress(ticket, VERSION, OTHER_UPLOAD))
                .isInstanceOf(ResponseStatusException.class);
        verify(flow, never()).ticketChunk(any(), any(), anyString(), org.mockito.ArgumentMatchers.anyLong(), any(), anyString());
        verify(file, never()).getBytes();
    }

    @Test
    void aValidTicketReachesTheApplicationAsItsAuthor() throws Exception {
        AttachmentUploadTickets tickets = new AttachmentUploadTickets(clock, json);
        AttachmentChunkController controller = new AttachmentChunkController(flow, tickets);
        String ticket = tickets.issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, clock.instant().plusSeconds(60)).value();
        MultipartFile file = mock(MultipartFile.class);
        byte[] bytes = {1, 2, 3, 4};
        when(file.getBytes()).thenReturn(bytes);
        when(flow.ticketChunk(AuthorId.of(AUTHOR), new TicketBinding(ATTACHMENT, 4L, SHA), UPLOAD, 2L, bytes, SHA)).thenReturn(new Received(2, 4));
        when(flow.ticketUploadStatus(AuthorId.of(AUTHOR), new TicketBinding(ATTACHMENT, 4L, SHA), UPLOAD)).thenReturn(new Status("upload", UPLOAD, ATTACHMENT,
                0, "STAGING", "a.bin", "application/octet-stream", 4L, SHA, clock.instant(), 4L, 3L, null));

        assertThat(controller.upload(ticket, VERSION, UPLOAD, 2, SHA, file)).isEqualTo(new Received(2, 4));
        var progress = controller.progress(ticket, VERSION, UPLOAD);
        assertThat(progress.attachmentId()).isEqualTo(ATTACHMENT);
        assertThat(progress.received()).isEqualTo(4L);
        assertThat(progress.sequence()).isEqualTo(3L);
        assertThat(progress.state()).isEqualTo("STAGING");
    }

    @Test
    void everyRefusalOfTheApplicationIsMappedToAStatusWithOnlyItsCode() {
        AttachmentChunkController controller = new AttachmentChunkController(flow,
                new AttachmentUploadTickets(clock, json));

        assertThat(controller.ledgerError(new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of("a"))).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.ledgerError(new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of("a")))
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.ledgerError(ValidationException.invalid("x", ValidationReason.REQUIRED)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        var conflict = controller.ledgerError(new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of()));
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).isEqualTo(new AttachmentChunkController.UploadError("ARTIFACT_CHUNK_CONFLICT"));
        assertThat(controller.ledgerError(new TransitionException(TransitionCode.TRANSITION_INVALID, List.of()))
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(controller.ledgerError(new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of()))
                .getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void aDownloadWithoutTheTicketOfThisKindIsForbiddenAndTheApplicationRefusalsKeepTheirStatus() {
        AttachmentDownloadTickets tickets = new AttachmentDownloadTickets(clock, json);
        AttachmentDownloadController controller = new AttachmentDownloadController(flow, tickets);
        String ticket = tickets.issue(AUTHOR, ATTACHMENT, 0).value();
        String foreign = new AttachmentUploadTickets(clock, json)
                .issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, clock.instant().plusSeconds(60)).value();

        for (String refused : new String[] {null, "garbage", foreign}) {
            assertThatThrownBy(() -> controller.download(refused, VERSION, new MockHttpServletResponse()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        when(flow.authorizeDownload(any(), anyString(), anyInt()))
                .thenThrow(new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of(ATTACHMENT)))
                .thenThrow(new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of("a")))
                .thenThrow(new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of()));
        HttpStatus[] expected = {HttpStatus.NOT_FOUND, HttpStatus.FORBIDDEN, HttpStatus.SERVICE_UNAVAILABLE};
        for (HttpStatus status : expected) {
            assertThatThrownBy(() -> controller.download(ticket, VERSION, new MockHttpServletResponse()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(status));
        }
    }
}
