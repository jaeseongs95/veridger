// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest.BodyPublishers;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.StagedUpload;
import org.veridger.mcp.support.TransferHttp;
import org.veridger.mcp.support.TransferHttp.Chunk;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.upload.TransferHeaders;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * The file transfers of the local attachment client carry no bearer token and no OAuth session: the signed ticket that
 * {@code artifact_begin} and {@code artifact_read} issue is the only credential of {@code /attachments/upload-chunk} and
 * {@code GET /attachments/download}, checked by the real security chains of the running server.
 */
@VeridgerKind("INT")
@McpServerTest
class AttachmentTicketTransferTest {

    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

    private static byte[] body(int length) {
        StringBuilder text = new StringBuilder(length + 64);
        for (int line = 0; text.length() < length; line++) {
            text.append("line ").append(line).append(": evidence of the transfer\n");
        }
        return text.substring(0, length).getBytes(StandardCharsets.UTF_8);
    }

    private static String text(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String downloadTicket(McpSession session, String author, String attachmentId, int seq) {
        return session.ok("artifact_read", new Read(attachmentId, seq, author), AttachmentOutputs.Download.class)
                .downloadTicket();
    }

    private static String upload(McpSession session, TransferHttp http, String author, byte[] original)
            throws Exception {
        StagedUpload staged = StagedUpload.begin(session, author, original);
        var accepted = http.post(staged.first().ticket(), Chunk.ofUpload(staged.first().uploadId(), 0, original));
        assertThat(accepted.statusCode()).isEqualTo(200);
        return session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class).attachmentId();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9635")
    @Test
    @DisplayName("ATA-045: a valid download ticket alone, with no bearer token, downloads the original")
    void aTicketWithoutABearerTokenDownloadsTheOriginal(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("ticket-download", "issue");
        byte[] original = body(4096);
        String attachmentId = upload(session, http, author, original);

        var response = http.download(downloadTicket(session, author, attachmentId, 0));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.body()).isEqualTo(original);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9636")
    @Test
    @DisplayName("ATA-045: a missing, forged, upload or foreign-origin request to the download path is 403 and never echoes the ticket")
    void aDownloadWithoutAValidTicketIsRefused(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("ticket-refused", "issue");
        String attachmentId = upload(session, http, author, body(256));
        String ticket = downloadTicket(session, author, attachmentId, 0);
        String uploadTicket = StagedUpload.begin(session, author, body(10)).first().ticket();

        assertThat(http.download(null).statusCode()).isEqualTo(403);
        for (String refused : List.of("tampered." + ticket, ticket + "aaaa", "no-separator", "a".repeat(3000),
                uploadTicket)) {
            var response = http.download(refused);
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(text(response.body())).doesNotContain(refused);
        }
        assertThat(http.send(http.request(TransferHttp.DOWNLOAD_PATH).header(TransferHeaders.DOWNLOAD, ticket)
                .header("Origin", "https://evil.example")).statusCode()).isEqualTo(403);
        assertThat(http.send(http.request(TransferHttp.DOWNLOAD_PATH).header(TransferHeaders.DOWNLOAD, ticket)
                .header("Origin", McpTestSettings.ALLOWED_ORIGIN)).statusCode()).isEqualTo(200);
        assertThat(http.send(http.request(TransferHttp.DOWNLOAD_PATH).header(TransferHeaders.UPLOAD, ticket))
                .statusCode()).isEqualTo(403);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9637")
    @Test
    @DisplayName("ATA-045: each download ticket is bound to its file, and the author's live grant is checked again at transfer")
    void aDownloadTicketIsBoundToItsFileAndRechecksTheGrant(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("ticket-bound", "issue");
        List<byte[]> originals = List.of(body(300), body(500));
        StagedUpload staged = StagedUpload.begin(session, author, originals.get(0), originals.get(1));
        for (int index = 0; index < 2; index++) {
            StagedUpload.File file = staged.files().get(index);
            assertThat(http.post(file.ticket(), Chunk.ofUpload(file.uploadId(), 0, originals.get(index))).statusCode())
                    .isEqualTo(200);
        }
        session.ok("artifact_finish", new Finish(staged.attachmentId(), author), AttachmentOutputs.Finished.class);
        String ticketOfFirst = downloadTicket(session, author, staged.attachmentId(), 0);
        String ticketOfSecond = downloadTicket(session, author, staged.attachmentId(), 1);

        assertThat(http.download(ticketOfFirst).body()).isEqualTo(originals.get(0));
        assertThat(http.download(ticketOfSecond).body()).isEqualTo(originals.get(1));
        scenario.bean(GrantService.class).revoke(new RevokeCommand(author, scenario.projectId(), null),
                TestOwners.OWNER);
        assertThat(http.download(ticketOfFirst).statusCode()).isEqualTo(403);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9638")
    @Test
    @DisplayName("ATA-045: an upload ticket alone uploads every chunk of a file, the MCP finish seals it and the original comes back")
    void anUploadTicketWithoutABearerTokenTransfersChunksThatFinishSeals(McpSession session, Scenario scenario,
            TransferHttp http) throws Exception {
        String author = scenario.actorWith("ticket-upload", "issue");
        int chunk = AttachmentProperties.CHUNK_BYTES;
        byte[] original = body(chunk + 1000);
        StagedUpload staged = StagedUpload.begin(session, author, original);
        String ticket = staged.first().ticket();
        assertThat(ticket).isNotBlank();
        String uploadId = staged.first().uploadId();
        byte[] head = Arrays.copyOfRange(original, 0, chunk);
        byte[] tail = Arrays.copyOfRange(original, chunk, original.length);

        var first = http.post(ticket, Chunk.ofUpload(uploadId, 0, head));
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(session.mapper().readTree(first.body()).path("received").asLong()).isEqualTo(chunk);
        JsonNode progress = session.mapper().readTree(http.uploadProgress(ticket, uploadId).body());
        assertThat(progress.path("received").asLong()).isEqualTo(chunk);
        assertThat(progress.path("sequence").asLong()).isEqualTo(1);
        assertThat(progress.path("size").asLong()).isEqualTo(original.length);
        assertThat(progress.path("sha256").asString()).isEqualTo(AttachmentCalls.sha256(original));
        assertThat(http.post(ticket, Chunk.ofUpload(uploadId, 1, tail)).statusCode()).isEqualTo(200);

        var finished = session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(finished.files()).hasSize(1);
        assertThat(finished.files().getFirst().sha256()).isEqualTo(AttachmentCalls.sha256(original));
        assertThat(http.download(downloadTicket(session, author, staged.attachmentId(), 0)).body())
                .isEqualTo(original);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9639")
    @Test
    @DisplayName("ATA-045: an upload without a valid ticket for that upload is 403: none, forged, a download ticket, another file's")
    void anUploadWithoutAValidTicketIsRefused(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("ticket-upload-refused", "issue");
        byte[] original = body(64);
        StagedUpload staged = StagedUpload.begin(session, author, original, body(65));
        StagedUpload.File first = staged.first();
        StagedUpload.File second = staged.files().get(1);
        String attachmentId = upload(session, http, author, body(32));
        String downloadTicket = downloadTicket(session, author, attachmentId, 0);
        Chunk chunk = Chunk.ofUpload(first.uploadId(), 0, original);

        assertThat(http.post(null, chunk).statusCode()).isEqualTo(403);
        for (String refused : List.of("tampered." + first.ticket(), downloadTicket, "x")) {
            var response = http.post(refused, chunk);
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(response.body()).doesNotContain(refused);
        }
        // the ticket of the second file does not open the first
        assertThat(http.post(second.ticket(), chunk).statusCode()).isEqualTo(403);
        // a bearer token is no credential for the transfer
        assertThat(http.send(http.request(TransferHttp.UPLOAD_PATH)
                .header("Authorization", "Bearer " + McpTestSettings.TOKEN)
                .header("Content-Type", "multipart/form-data; boundary=x")
                .POST(BodyPublishers.ofString("--x--\r\n"))).statusCode()).isEqualTo(403);
        assertThat(http.uploadProgress(null, first.uploadId()).statusCode()).isEqualTo(403);
        assertThat(http.uploadProgress(first.ticket(), second.uploadId()).statusCode()).isEqualTo(403);
        assertThat(http.post(first.ticket(), chunk).statusCode()).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9640")
    @Test
    @DisplayName("ATA-045: a chunk that fails the checks of the upload is refused: wrong chunk hash, wrong order, too many bytes, empty")
    void theUploadChecksSurviveTheTicketTransport(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("ticket-upload-checks", "issue");
        byte[] original = {0, 1, -1, 10};
        StagedUpload.File staged = StagedUpload.begin(session, author, original).first();
        String ticket = staged.ticket();
        String uploadId = staged.uploadId();
        Chunk chunk = Chunk.ofUpload(uploadId, 0, original);

        var mismatch = http.post(ticket, chunk.claiming(AttachmentCalls.sha256(new byte[] {2})));
        assertThat(mismatch.statusCode()).isEqualTo(409);
        assertThat(session.mapper().readTree(mismatch.body()).path("code").asString()).isEqualTo("CHUNK_HASH_MISMATCH");
        assertThat(http.post(ticket, Chunk.ofUpload(uploadId, 2, original)).statusCode()).isEqualTo(409);
        byte[] oversized = {0, 1, -1, 10, 11};
        assertThat(http.post(ticket, Chunk.ofUpload(uploadId, 0, oversized)).statusCode()).isEqualTo(409);
        assertThat(http.post(ticket, Chunk.ofUpload(uploadId, 0, new byte[0]).claiming(chunk.sha256())).statusCode())
                .isEqualTo(400);
        var accepted = http.post(ticket, chunk);
        assertThat(accepted.statusCode()).isEqualTo(200);
        assertThat(http.post(ticket, chunk).body()).isEqualTo(accepted.body());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9641")
    @Test
    @DisplayName("ATA-045: the author's live grant is checked again at every chunk: a revoked author's ticket is refused")
    void aRevokedAuthorCannotUploadWithAnIssuedTicket(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("ticket-upload-revoked", "issue");
        byte[] original = body(40);
        StagedUpload.File staged = StagedUpload.begin(session, author, original).first();
        scenario.bean(GrantService.class).revoke(new RevokeCommand(author, scenario.projectId(), null),
                TestOwners.OWNER);

        var response = http.post(staged.ticket(), Chunk.ofUpload(staged.uploadId(), 0, original));

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9642")
    @Test
    @DisplayName("ATA-045: the MCP endpoint and every other path still need the bearer token")
    void theBearerChainIsUnchanged(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("ticket-regression", "issue");
        String ticket = StagedUpload.begin(session, author, body(8)).first().ticket();

        assertThat(http.send(http.request("/mcp")
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .header(TransferHeaders.UPLOAD, ticket).POST(BodyPublishers.ofString(PING))).statusCode())
                .isEqualTo(401);
        assertThat(http.send(http.request("/mcp").header("Authorization", "Bearer wrong")
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .POST(BodyPublishers.ofString(PING))).statusCode()).isEqualTo(401);
        assertThat(http.send(http.request("/attachments/other").header(TransferHeaders.DOWNLOAD, ticket)).statusCode())
                .isEqualTo(401);
    }
}
