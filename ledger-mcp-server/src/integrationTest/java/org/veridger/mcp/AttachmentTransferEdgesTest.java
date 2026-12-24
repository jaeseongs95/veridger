// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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

/**
 * The edges of the two transfer paths on the real security chains of the running server: the methods and the paths that are
 * not the transfer, a ticket header that is not exactly one, an outside Origin, a body that is too large, a retry of the same
 * chunk at the same time, a repeated {@code artifact_begin} that asks for new tickets, and a file of 0 bytes.
 */
@VeridgerKind("INT")
@McpServerTest
class AttachmentTransferEdgesTest {

    private static String text(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString();
    }

    /** The status of a request without a body that carries the ticket in the header of an upload. */
    private static int withUploadTicket(TransferHttp http, String method, String path, String ticket)
            throws IOException, InterruptedException {
        return http.send(http.request(path).method(method, HttpRequest.BodyPublishers.noBody())
                .header(TransferHeaders.UPLOAD, ticket)).statusCode();
    }

    /** The status of a request without a body that carries the ticket in the header of a download. */
    private static int withDownloadTicket(TransferHttp http, String method, String path, String ticket)
            throws IOException, InterruptedException {
        return http.send(http.request(path).method(method, HttpRequest.BodyPublishers.noBody())
                .header(TransferHeaders.DOWNLOAD, ticket)).statusCode();
    }

    private static long received(McpSession session, HttpResponse<String> progress) {
        return session.mapper().readTree(progress.body()).path("received").asLong();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9645")
    @Test
    @DisplayName("any other method on the two paths is 403, a path with a trailing slash is not a transfer path (401 from the bearer chain)")
    void onlyTheTransferMethodsAndPathsAreOpen(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("edges-methods", "issue");
        String ticket = StagedUpload.begin(session, author, new byte[] {1, 2, 3}).first().ticket();
        String upload = TransferHttp.UPLOAD_PATH;
        String download = TransferHttp.DOWNLOAD_PATH;

        for (String method : List.of("OPTIONS", "HEAD", "PUT", "DELETE", "PATCH")) {
            assertThat(withUploadTicket(http, method, upload, ticket)).as(method + " upload").isEqualTo(403);
            assertThat(withDownloadTicket(http, method, download, ticket)).as(method + " download").isEqualTo(403);
        }
        assertThat(withDownloadTicket(http, "POST", download, ticket)).isEqualTo(403);
        assertThat(withUploadTicket(http, "GET", upload + "/", ticket)).isEqualTo(401);
        assertThat(withDownloadTicket(http, "GET", download + "/", ticket)).isEqualTo(401);
        assertThat(withUploadTicket(http, "POST", upload + "/", ticket)).isEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9646")
    @Test
    @DisplayName("ATA-045: a ticket header that is sent twice is 403, even when one of the two is the valid ticket; an outside Origin is 403 on the upload paths too")
    void exactlyOneTicketHeaderAndNoForeignOrigin(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("edges-headers", "issue");
        byte[] bytes = {1, 2, 3};
        StagedUpload.File staged = StagedUpload.begin(session, author, bytes).first();
        String ticket = staged.ticket();
        String progress = TransferHttp.progressOf(staged.uploadId());

        assertThat(http.uploadProgress(ticket, staged.uploadId()).statusCode()).isEqualTo(200);
        for (List<String> pair : List.of(List.of(ticket, ticket), List.of(ticket, "garbage"),
                List.of("garbage", ticket))) {
            assertThat(http.send(http.request(progress).header(TransferHeaders.UPLOAD, pair.getFirst())
                    .header(TransferHeaders.UPLOAD, pair.getLast())).statusCode()).isEqualTo(403);
        }
        assertThat(http.send(http.request(progress).header(TransferHeaders.UPLOAD, ticket)
                .header("Origin", "https://evil.example")).statusCode()).isEqualTo(403);
        assertThat(http.send(http.request(progress).header(TransferHeaders.UPLOAD, ticket)
                .header("Origin", McpTestSettings.ALLOWED_ORIGIN)).statusCode()).isEqualTo(200);

        Chunk chunk = Chunk.ofUpload(staged.uploadId(), 0, bytes);
        assertThat(http.send(chunk.on(http.request(TransferHttp.UPLOAD_PATH)).header(TransferHeaders.UPLOAD, ticket)
                .header("Origin", "https://evil.example")).statusCode()).isEqualTo(403);
        assertThat(http.send(chunk.on(http.request(TransferHttp.UPLOAD_PATH)).header(TransferHeaders.UPLOAD, ticket)
                .header(TransferHeaders.UPLOAD, ticket)).statusCode()).isEqualTo(403);
        assertThat(http.send(http.request(TransferHttp.DOWNLOAD_PATH).header(TransferHeaders.DOWNLOAD, "a.b")
                .header(TransferHeaders.DOWNLOAD, "c.d")).statusCode()).isEqualTo(403);
        assertThat(http.post(ticket, chunk).statusCode()).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9647")
    @Test
    @DisplayName("a multipart body over the 272 KiB limit is refused before the file is read, with a status and a code, and the upload stays where it was")
    void anOversizedMultipartBodyIsRefused(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("edges-large", "issue");
        byte[] declared = new byte[400_000];
        StagedUpload.File staged = StagedUpload.begin(session, author, declared).first();

        var response = http.post(staged.ticket(), Chunk.ofUpload(staged.uploadId(), 0, declared));

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(session.mapper().readTree(response.body()).path("code").asString()).isEqualTo("PAYLOAD_TOO_LARGE");
        assertThat(response.body()).doesNotContain(staged.ticket());
        assertThat(received(session, http.uploadProgress(staged.ticket(), staged.uploadId()))).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9648")
    @Test
    @DisplayName("the same chunk sent at the same time is applied once: the answers are the same acknowledgement or 409 ARTIFACT_BUSY")
    void theSameSequenceSentConcurrentlyIsAppliedOnce(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String author = scenario.actorWith("edges-concurrent", "issue");
        byte[] chunk = new byte[200_000];
        new java.util.Random(3).nextBytes(chunk);
        StagedUpload staged = StagedUpload.begin(session, author, chunk);
        StagedUpload.File file = staged.first();

        List<HttpResponse<String>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> pending = new ArrayList<>();
            for (int attempt = 0; attempt < 8; attempt++) {
                Callable<HttpResponse<String>> call = () -> http.post(file.ticket(),
                        Chunk.ofUpload(file.uploadId(), 0, chunk));
                pending.add(pool.submit(call));
            }
            for (Future<HttpResponse<String>> one : pending) {
                answers.add(one.get());
            }
        }

        assertThat(answers).allSatisfy(answer -> {
            if (answer.statusCode() == 200) {
                assertThat(answer.body()).contains("\"received\":" + chunk.length);
            } else {
                assertThat(answer.statusCode()).isEqualTo(409);
                assertThat(answer.body()).contains("ARTIFACT_BUSY");
            }
        });
        assertThat(answers).anyMatch(answer -> answer.statusCode() == 200);
        assertThat(received(session, http.uploadProgress(file.ticket(), file.uploadId()))).isEqualTo(chunk.length);
        assertThat(session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class).files()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9649")
    @Test
    @DisplayName("begin with the same operationKey answers the same upload with a ticket that works; both tickets open the upload")
    void aRepeatedBeginAnswersTheSameUploadWithAWorkingTicket(McpSession session, Scenario scenario,
            TransferHttp http) throws Exception {
        String author = scenario.actorWith("edges-reissue", "issue");
        String key = UUID.randomUUID().toString();
        byte[] file = {5, 6, 7, 8};
        StagedUpload first = StagedUpload.begin(session, author, key, file);
        assertThat(http.post(first.first().ticket(), Chunk.ofUpload(first.first().uploadId(), 0, file)).statusCode())
                .isEqualTo(200);

        StagedUpload again = StagedUpload.begin(session, author, key, file);

        assertThat(again.attachmentId()).isEqualTo(first.attachmentId());
        assertThat(again.first().uploadId()).isEqualTo(first.first().uploadId());
        assertThat(again.first().ticket()).isNotBlank();
        for (StagedUpload.File staged : List.of(first.first(), again.first())) {
            var progress = http.uploadProgress(staged.ticket(), staged.uploadId());
            assertThat(progress.statusCode()).isEqualTo(200);
            assertThat(received(session, progress)).isEqualTo(file.length);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9650")
    @Test
    @DisplayName("a file of 0 bytes has no chunk: finish seals it, an empty chunk is 400, and the download is empty")
    void aFileOfZeroBytesNeedsNoChunk(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("edges-empty", "issue");
        StagedUpload staged = StagedUpload.begin(session, author, new byte[0]);

        assertThat(http.post(staged.first().ticket(), Chunk.ofUpload(staged.first().uploadId(), 0, new byte[0]))
                .statusCode()).isEqualTo(400);
        var sealed = session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(sealed.files().getFirst().size()).isZero();

        var plan = session.ok("artifact_read", new Read(staged.attachmentId(), 0, author),
                AttachmentOutputs.Download.class);
        var download = http.download(plan.downloadTicket());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(text(download.body())).isEmpty();
    }
}
