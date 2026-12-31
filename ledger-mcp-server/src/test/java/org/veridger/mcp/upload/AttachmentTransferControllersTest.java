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

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.value.AuthorId;
import tools.jackson.databind.json.JsonMapper;

/**
 * The controllers of the file transfers check the signed ticket themselves, although the security chain does it first,
 * before the body is read. They let a refusal of the application through to the advice of the server, which answers it
 * with the one status of its failure (LedgerFailureStatusTest).
 */
@VeridgerKind("UNIT")
@SpringJUnitConfig({AttachmentUploadTickets.class, AttachmentDownloadTickets.class, AttachmentChunkController.class,
        AttachmentDownloadController.class, AttachmentTransferControllersTest.Surroundings.class})
@TestPropertySource(properties = "ledger.attachments.directory=unused")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class AttachmentTransferControllersTest {

    /** The version header of a client of this release: these cases are about the ticket, not the version. */
    private static final String VERSION = ProductVersion.current().text();

    private static final String AUTHOR = "claude:example";
    private static final String ATTACHMENT = "fe516cc0-f343-456e-98bf-dfef6fc499c4";
    private static final String UPLOAD = "11111111-2222-3333-4444-555555555555";
    private static final String OTHER_UPLOAD = "99999999-2222-3333-4444-555555555555";
    private static final String SHA = "a".repeat(64);

    /** What the classes under test are given that is no part of the server. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Surroundings {

        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), java.time.ZoneOffset.UTC);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean(LedgerIdConfiguration.RANDOM)
        SecureRandom random() {
            return new SecureRandom();
        }
    }

    @MockitoBean
    private AttachmentFlow flow;

    private final Clock clock;
    private final AttachmentUploadTickets uploadTickets;
    private final AttachmentDownloadTickets downloadTickets;
    private final AttachmentChunkController chunkController;
    private final AttachmentDownloadController downloadController;

    AttachmentTransferControllersTest(Clock clock, AttachmentUploadTickets uploadTickets,
            AttachmentDownloadTickets downloadTickets, AttachmentChunkController chunkController,
            AttachmentDownloadController downloadController) {
        this.clock = clock;
        this.uploadTickets = uploadTickets;
        this.downloadTickets = downloadTickets;
        this.chunkController = chunkController;
        this.downloadController = downloadController;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6774")
    @Test
    void anUploadWithoutTheTicketOfThatUploadIsForbiddenBeforeAnythingIsRead() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        String ticket = uploadTickets.issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, clock.instant().plusSeconds(60)).value();

        for (String refused : new @Nullable String[] {null, "garbage", ticket + "x"}) {
            assertThatThrownBy(() -> chunkController.upload(refused, VERSION, UPLOAD, 0, SHA, file))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
            assertThatThrownBy(() -> chunkController.progress(refused, VERSION, UPLOAD))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        assertThatThrownBy(() -> chunkController.upload(ticket, VERSION, OTHER_UPLOAD, 0, SHA, file))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> chunkController.progress(ticket, VERSION, OTHER_UPLOAD))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(flow, never()).ticketChunk(any(), any(), anyString(), org.mockito.ArgumentMatchers.anyLong(), any(), anyString());
        verify(file, never()).getBytes();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6775")
    @Test
    void aValidTicketReachesTheApplicationAsItsAuthor() throws Exception {
        String ticket = uploadTickets.issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, clock.instant().plusSeconds(60)).value();
        MultipartFile file = mock(MultipartFile.class);
        byte[] bytes = {1, 2, 3, 4};
        when(file.getBytes()).thenReturn(bytes);
        when(flow.ticketChunk(AuthorId.of(AUTHOR), new TicketBinding(ATTACHMENT, 4L, SHA), UPLOAD, 2L, bytes, SHA))
                .thenReturn(new Received(2, 4));
        when(flow.ticketUploadStatus(AuthorId.of(AUTHOR), new TicketBinding(ATTACHMENT, 4L, SHA), UPLOAD))
                .thenReturn(new Status("upload", UPLOAD, ATTACHMENT,
                0, "STAGING", "a.bin", "application/octet-stream", 4L, SHA, clock.instant(), 4L, 3L, null));

        assertThat(chunkController.upload(ticket, VERSION, UPLOAD, 2, SHA, file)).isEqualTo(new Received(2, 4));
        var progress = chunkController.progress(ticket, VERSION, UPLOAD);
        assertThat(progress.attachmentId()).isEqualTo(ATTACHMENT);
        assertThat(progress.received()).isEqualTo(4L);
        assertThat(progress.sequence()).isEqualTo(3L);
        assertThat(progress.state()).isEqualTo("STAGING");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6917")
    @Test
    @DisplayName("a download without a ticket for downloads is forbidden, and a refusal of the application leaves before any header of "
            + "the file")
    void aDownloadWithoutTheTicketOfThisKindIsForbiddenAndTheApplicationRefusalsGoToTheAdviceBeforeAnyByte() {
        String ticket = downloadTickets.issue(AUTHOR, ATTACHMENT, 0).value();
        String foreign = uploadTickets
                .issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, clock.instant().plusSeconds(60)).value();

        for (String refused : new @Nullable String[] {null, "garbage", foreign}) {
            assertThatThrownBy(() -> downloadController.download(refused, VERSION, new MockHttpServletResponse()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        LedgerException[] refusals = {new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of(ATTACHMENT)),
                new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of("a")),
                new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of())};
        when(flow.authorizeDownload(any(), anyString(), anyInt()))
                .thenThrow(refusals[0]).thenThrow(refusals[1]).thenThrow(refusals[2]);
        for (LedgerException refusal : refusals) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            assertThatThrownBy(() -> downloadController.download(ticket, VERSION, response)).isSameAs(refusal);
            assertThat(response.getHeader("Content-Disposition")).isNull();
        }
    }
}
