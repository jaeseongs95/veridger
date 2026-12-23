// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.mcp.upload.AttachmentUploadTickets;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class AttachmentUploadTicketsTest {

    private static final String UPLOAD = "11111111-2222-3333-4444-555555555555";
    private static final String ATTACHMENT = "fe516cc0-f343-456e-98bf-dfef6fc499c4";
    private static final String SHA = "a".repeat(64);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6572")
    @Test
    void aTicketIsBoundToOneUploadAndOutlivesItsSessionByTheGraceOnly() {
        Instant now = Instant.parse("2026-11-10T00:00:00Z");
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(now);
        JsonMapper json = JsonMapper.builder().build();
        AttachmentUploadTickets signer = new AttachmentUploadTickets(clock, json);
        Instant sessionEnds = now.plusSeconds(600);

        var ticket = signer.issue("claude:example", ATTACHMENT, UPLOAD, 12L, SHA, sessionEnds);
        long expiry = sessionEnds.plusSeconds(3600).getEpochSecond();

        assertThat(ticket.expiresAt()).isEqualTo(Instant.ofEpochSecond(expiry));
        assertThat(ticket.toString()).doesNotContain(ticket.value());
        assertThat(signer.verify(ticket.value())).contains(
                new AttachmentUploadTickets.Claims("upload", "claude:example", ATTACHMENT, UPLOAD, 12L, SHA, expiry));
        assertThat(signer.verify(null)).isEmpty();
        assertThat(signer.verify("a".repeat(2049))).isEmpty();
        assertThat(signer.verify("no-separator")).isEmpty();
        assertThat(signer.verify("invalid%." + ticket.value())).isEmpty();
        assertThat(signer.verify(ticket.value() + "aaaaaaaa")).isEmpty();
        assertThat(new AttachmentUploadTickets(clock, json).verify(ticket.value())).isEmpty();

        when(clock.instant()).thenReturn(ticket.expiresAt().minusSeconds(1));
        assertThat(signer.verify(ticket.value())).isPresent();
        when(clock.instant()).thenReturn(ticket.expiresAt());
        assertThat(signer.verify(ticket.value())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6573")
    @Test
    void aDownloadTicketIsNeverAnUploadTicketAndTheOtherWayAround() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        JsonMapper json = JsonMapper.builder().build();
        AttachmentUploadTickets uploads = new AttachmentUploadTickets(clock, json);
        AttachmentDownloadTickets downloads = new AttachmentDownloadTickets(clock, json);

        var upload = uploads.issue("claude:example", ATTACHMENT, UPLOAD, 1L, SHA, clock.instant().plusSeconds(60));
        var download = downloads.issue("claude:example", ATTACHMENT, 0);

        assertThat(downloads.verify(upload.value())).isEmpty();
        assertThat(uploads.verify(download.value())).isEmpty();
        assertThat(uploads.verify(upload.value())).isPresent();
        assertThat(downloads.verify(download.value())).isPresent();
    }
}
