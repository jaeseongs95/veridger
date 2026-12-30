// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.upload.SignedTickets;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class AttachmentDownloadTicketsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6568")
    @Test
    void aTicketIsBoundToOneFileAndExpiresAtTheDeadline() {
        Instant now = Instant.parse("2026-11-10T00:00:00Z");
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(now);
        JsonMapper json = JsonMapper.builder().build();
        AttachmentDownloadTickets signer = new AttachmentDownloadTickets(clock, new SignedTickets(clock, json, new SecureRandom()));
        String id = "fe516cc0-f343-456e-98bf-dfef6fc499c4";
        var ticket = signer.issue("codex:example", id, 12);
        long expiration = now.plusSeconds(300).getEpochSecond();

        assertThat(ticket.expiresAt()).isEqualTo(Instant.ofEpochSecond(expiration));
        assertThat(signer.verify(ticket.value())).contains(
                new AttachmentDownloadTickets.Claims("download", "codex:example", id, 12, expiration));

        when(clock.instant()).thenReturn(ticket.expiresAt());
        assertThat(signer.verify(ticket.value())).isEmpty();
    }
}
