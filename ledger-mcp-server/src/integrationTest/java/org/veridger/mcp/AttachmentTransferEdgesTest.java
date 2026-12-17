// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import org.veridger.attestation.ProductVersion;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.BeginFile;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;

/**
 * The edges of the two transfer paths on the real security chains of the running server: the methods and the paths that are
 * not the transfer, a ticket header that is not exactly one, an outside Origin, a body that is too large, a retry of the same
 * chunk at the same time, a begin that is repeated for new tickets, and a file of 0 bytes.
 */
@McpServerTest
class AttachmentTransferEdgesTest {

    private static final String UPLOAD_HEADER = "X-Veridger-Upload";
    private static final String DOWNLOAD_HEADER = "X-Veridger-Download";
    private static final String UPLOAD_PATH = "/attachments/upload-chunk";
    private static final String DOWNLOAD_PATH = "/attachments/download";

    private static HttpClient http;

    @BeforeAll
    static void openClient() {
        http = HttpClient.newHttpClient();
    }

    @AfterAll
    static void closeClient() {
        http.close();
    }

    private record Staged(String attachmentId, String uploadId, String ticket) {
    }

    private static URI uri(Environment environment, String path) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + path);
    }

    private static String text(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static Staged begin(McpSession session, String author, String operationKey, byte[] file) {
        var result = session.call("artifact_begin", Begin.ofBundle(operationKey,
                List.of(BeginFile.of("file.bin", "application/octet-stream", file)), author));
        assertThat(result.isError()).isFalse();
        JsonNode data = session.mapper().valueToTree(result.structuredContent()).path("data");
        JsonNode entry = data.path("files").get(0);
        return new Staged(data.path("attachmentId").asString(), entry.path("uploadId").asString(),
                entry.path("uploadTicket").asString());
    }

    private static HttpRequest.BodyPublisher multipart(String boundary, String uploadId, long sequence, String sha256,
            byte[] chunk) {
        String form = field(boundary, "uploadId", uploadId) + field(boundary, "sequence", Long.toString(sequence))
                + field(boundary, "chunkSha256", sha256)
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        return HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(form),
                HttpRequest.BodyPublishers.ofByteArray(chunk),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    private static HttpResponse<String> post(URI endpoint, Staged staged, long sequence, byte[] chunk)
            throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        return http.send(HttpRequest.newBuilder(endpoint).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(UPLOAD_HEADER, staged.ticket())
                .POST(multipart(boundary, staged.uploadId(), sequence, AttachmentCalls.sha256(chunk), chunk)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> send(String method, URI endpoint, String... headers)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.noBody());
        for (int index = 0; index < headers.length; index += 2) {
            request.header(headers[index], headers[index + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("any other method on the two paths is 403, a path with a trailing slash is not a transfer path (401 from the bearer chain)")
    void onlyTheTransferMethodsAndPathsAreOpen(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("edges-methods", "issue");
        Staged staged = begin(session, author, UUID.randomUUID().toString(), new byte[] {1, 2, 3});
        URI upload = uri(environment, UPLOAD_PATH);
        URI download = uri(environment, DOWNLOAD_PATH);

        for (String method : List.of("OPTIONS", "HEAD", "PUT", "DELETE", "PATCH")) {
            assertThat(send(method, upload, UPLOAD_HEADER, staged.ticket()).statusCode()).as(method + " upload")
                    .isEqualTo(403);
            assertThat(send(method, download, DOWNLOAD_HEADER, staged.ticket()).statusCode())
                    .as(method + " download").isEqualTo(403);
        }
        assertThat(send("POST", download, DOWNLOAD_HEADER, staged.ticket()).statusCode()).isEqualTo(403);
        assertThat(send("GET", uri(environment, UPLOAD_PATH + "/"), UPLOAD_HEADER, staged.ticket()).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", uri(environment, DOWNLOAD_PATH + "/"), DOWNLOAD_HEADER, staged.ticket())
                .statusCode()).isEqualTo(401);
        assertThat(send("POST", uri(environment, UPLOAD_PATH + "/"), UPLOAD_HEADER, staged.ticket()).statusCode())
                .isEqualTo(401);
    }

    @Test
    @DisplayName("ATA-045: a ticket header that is sent twice is 403, even when one of the two is the valid ticket; an outside Origin is 403 on the upload paths too")
    void exactlyOneTicketHeaderAndNoForeignOrigin(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("edges-headers", "issue");
        Staged staged = begin(session, author, UUID.randomUUID().toString(), new byte[] {1, 2, 3});
        String status = UPLOAD_PATH + "?uploadId=" + staged.uploadId();
        URI progress = uri(environment, status);

        assertThat(send("GET", progress, UPLOAD_HEADER, staged.ticket()).statusCode()).isEqualTo(200);
        assertThat(send("GET", progress, UPLOAD_HEADER, staged.ticket(), UPLOAD_HEADER, staged.ticket()).statusCode())
                .isEqualTo(403);
        assertThat(send("GET", progress, UPLOAD_HEADER, staged.ticket(), UPLOAD_HEADER, "garbage").statusCode())
                .isEqualTo(403);
        assertThat(send("GET", progress, UPLOAD_HEADER, "garbage", UPLOAD_HEADER, staged.ticket()).statusCode())
                .isEqualTo(403);
        assertThat(send("GET", progress, UPLOAD_HEADER, staged.ticket(), "Origin", "https://evil.example")
                .statusCode()).isEqualTo(403);
        assertThat(send("GET", progress, UPLOAD_HEADER, staged.ticket(), "Origin", McpTestSettings.ALLOWED_ORIGIN)
                .statusCode()).isEqualTo(200);

        String boundary = UUID.randomUUID().toString();
        byte[] chunk = {1, 2, 3};
        HttpRequest.Builder foreign = HttpRequest.newBuilder(uri(environment, UPLOAD_PATH)).header("X-Veridger-Client-Version", ProductVersion.current().text())
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(UPLOAD_HEADER, staged.ticket()).header("Origin", "https://evil.example")
                .POST(multipart(boundary, staged.uploadId(), 0, AttachmentCalls.sha256(chunk), chunk));
        assertThat(http.send(foreign.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        HttpRequest.Builder twice = HttpRequest.newBuilder(uri(environment, UPLOAD_PATH)).header("X-Veridger-Client-Version", ProductVersion.current().text())
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(UPLOAD_HEADER, staged.ticket()).header(UPLOAD_HEADER, staged.ticket())
                .POST(multipart(boundary, staged.uploadId(), 0, AttachmentCalls.sha256(chunk), chunk));
        assertThat(http.send(twice.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        assertThat(send("GET", uri(environment, DOWNLOAD_PATH), DOWNLOAD_HEADER, "a.b", DOWNLOAD_HEADER, "c.d")
                .statusCode()).isEqualTo(403);
        assertThat(post(uri(environment, UPLOAD_PATH), staged, 0, chunk).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("a multipart body over the 272 KiB limit is refused before the file is read, with a status and a code, and the upload stays where it was")
    void anOversizedMultipartBodyIsRefused(McpSession session, Scenario scenario, @Autowired Environment environment)
            throws Exception {
        String author = scenario.actorWith("edges-large", "issue");
        byte[] declared = new byte[400_000];
        Staged staged = begin(session, author, UUID.randomUUID().toString(), declared);

        var response = post(uri(environment, UPLOAD_PATH), staged, 0, declared);

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(session.mapper().readTree(response.body()).path("code").asString()).isEqualTo("PAYLOAD_TOO_LARGE");
        assertThat(response.body()).doesNotContain(staged.ticket());
        var progress = send("GET", uri(environment, UPLOAD_PATH + "?uploadId=" + staged.uploadId()), UPLOAD_HEADER,
                staged.ticket());
        assertThat(session.mapper().readTree(progress.body()).path("received").asLong()).isZero();
    }

    @Test
    @DisplayName("the same chunk sent at the same time is applied once: the answers are the same acknowledgement or 409 ARTIFACT_BUSY")
    void theSameSequenceSentConcurrentlyIsAppliedOnce(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("edges-concurrent", "issue");
        byte[] chunk = new byte[200_000];
        new java.util.Random(3).nextBytes(chunk);
        Staged staged = begin(session, author, UUID.randomUUID().toString(), chunk);
        URI endpoint = uri(environment, UPLOAD_PATH);

        List<HttpResponse<String>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> pending = new ArrayList<>();
            for (int attempt = 0; attempt < 8; attempt++) {
                Callable<HttpResponse<String>> call = () -> post(endpoint, staged, 0, chunk);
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
        var progress = send("GET", uri(environment, UPLOAD_PATH + "?uploadId=" + staged.uploadId()), UPLOAD_HEADER,
                staged.ticket());
        assertThat(session.mapper().readTree(progress.body()).path("received").asLong()).isEqualTo(chunk.length);
        assertThat(session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class).files()).hasSize(1);
    }

    @Test
    @DisplayName("begin with the same operationKey answers the same upload with a ticket that works; both tickets open the upload")
    void aRepeatedBeginAnswersTheSameUploadWithAWorkingTicket(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("edges-reissue", "issue");
        String key = UUID.randomUUID().toString();
        byte[] file = {5, 6, 7, 8};
        Staged first = begin(session, author, key, file);
        assertThat(post(uri(environment, UPLOAD_PATH), first, 0, file).statusCode()).isEqualTo(200);

        Staged again = begin(session, author, key, file);

        assertThat(again.attachmentId()).isEqualTo(first.attachmentId());
        assertThat(again.uploadId()).isEqualTo(first.uploadId());
        assertThat(again.ticket()).isNotBlank();
        for (Staged ticket : List.of(first, again)) {
            var progress = send("GET", uri(environment, UPLOAD_PATH + "?uploadId=" + ticket.uploadId()),
                    UPLOAD_HEADER, ticket.ticket());
            assertThat(progress.statusCode()).isEqualTo(200);
            assertThat(session.mapper().readTree(progress.body()).path("received").asLong()).isEqualTo(file.length);
        }
    }

    @Test
    @DisplayName("a file of 0 bytes has no chunk: finish seals it, an empty chunk is 400, and the download is empty")
    void aFileOfZeroBytesNeedsNoChunk(McpSession session, Scenario scenario, @Autowired Environment environment)
            throws Exception {
        String author = scenario.actorWith("edges-empty", "issue");
        Staged staged = begin(session, author, UUID.randomUUID().toString(), new byte[0]);

        assertThat(post(uri(environment, UPLOAD_PATH), staged, 0, new byte[0]).statusCode()).isEqualTo(400);
        var sealed = session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(sealed.files().getFirst().size()).isZero();

        var plan = session.ok("artifact_read", new Read(staged.attachmentId(), 0, author),
                AttachmentOutputs.Download.class);
        var download = http.send(HttpRequest.newBuilder(uri(environment, DOWNLOAD_PATH)).header("X-Veridger-Client-Version", ProductVersion.current().text()).GET()
                .header(DOWNLOAD_HEADER, plan.downloadTicket()).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(text(download.body())).isEmpty();
    }
}
