// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.MovableClock;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.support.StagedUpload;
import org.veridger.mcp.support.TransferHttp;
import org.veridger.mcp.support.TransferHttp.Chunk;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The expiries of the transfer, with a clock of the test that is moved after the signed MCP calls (a moved clock would make
 * their host attestations stale, so every MCP call is made before the clock moves and every transfer after it): an expired
 * ticket is 403, and an upload session that went idle while its ticket is still valid is 409 {@code ARTIFACT_EXPIRED}.
 */
@VeridgerKind("INT")
@McpServerTest
@Import(MovableClock.InTheContext.class)
@ResourceLock(SharedResources.SERVER_START)
class AttachmentTransferClockTest {

    @AfterEach
    void putTheClockBack(@Autowired MovableClock clock) {
        clock.reset();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9643")
    @Test
    @DisplayName("an upload session that went idle is 409 ARTIFACT_EXPIRED while its ticket is still valid; past the ticket expiry it is 403")
    void aSessionThatWentIdleIsExpiredAndATicketPastItsExpiryIsForbidden(McpSession session, Scenario scenario,
            TransferHttp http, @Autowired MovableClock clock) throws Exception {
        String author = scenario.actorWith("clock-session", "issue");
        byte[] file = {1, 2, 3};
        byte[] otherFile = {9, 9};
        StagedUpload.File staged = StagedUpload.begin(session, author, file).first();
        StagedUpload.File other = StagedUpload.begin(session, author, otherFile).first();

        clock.advance(Duration.ofMinutes(11));
        var idle = http.post(staged.ticket(), Chunk.ofUpload(staged.uploadId(), 0, file));
        assertThat(idle.statusCode()).isEqualTo(409);
        assertThat(idle.body()).contains("ARTIFACT_EXPIRED");

        clock.advance(Duration.ofMinutes(60));
        var past = http.post(other.ticket(), Chunk.ofUpload(other.uploadId(), 0, otherFile));
        assertThat(past.statusCode()).isEqualTo(403);
        assertThat(past.body()).doesNotContain(other.ticket());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9644")
    @Test
    @DisplayName("a download ticket is good for five minutes: 200 before, 403 after")
    void aDownloadTicketExpiresAfterFiveMinutes(McpSession session, Scenario scenario,
            TransferHttp http, @Autowired MovableClock clock) throws Exception {
        String author = scenario.actorWith("clock-download", "issue");
        byte[] file = {4, 5, 6};
        StagedUpload staged = StagedUpload.begin(session, author, file);
        assertThat(http.post(staged.first().ticket(), Chunk.ofUpload(staged.first().uploadId(), 0, file)).statusCode())
                .isEqualTo(200);
        session.ok("artifact_finish", new Finish(staged.attachmentId(), author), AttachmentOutputs.Finished.class);
        String ticket = session.ok("artifact_read", new Read(staged.attachmentId(), 0, author),
                AttachmentOutputs.Download.class).downloadTicket();

        clock.advance(Duration.ofMinutes(4));
        assertThat(http.download(ticket).statusCode()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(2));
        assertThat(http.download(ticket).statusCode()).isEqualTo(403);
    }
}
