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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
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
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;

/**
 * The file transfers of the local attachment client carry no bearer token and no OAuth session: the signed ticket that
 * {@code artifact_begin} and {@code artifact_read} issue is the only credential of {@code /attachments/upload-chunk} and
 * {@code GET /attachments/download}, checked by the real security chains of the running server.
 */
@McpServerTest
class AttachmentTicketTransferTest {

    private static final String DOWNLOAD_HEADER = "X-Veridger-Download";
    private static final String UPLOAD_HEADER = "X-Veridger-Upload";

    private static HttpClient http;

    @BeforeAll
    static void openClient() {
        http = HttpClient.newHttpClient();
    }

    @AfterAll
    static void closeClient() {
        http.close();
    }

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

    private static URI uri(Environment environment, String path) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + path);
    }

    /** One staged file: its upload id and the signed ticket of {@code artifact_begin}, read from the raw wire data. */
    private record Staged(String attachmentId, List<String> uploadIds, List<String> tickets) {
    }

    private static Staged begin(McpSession session, String author, byte[]... files) {
        List<BeginFile> declared = new ArrayList<>();
        for (int index = 0; index < files.length; index++) {
            declared.add(BeginFile.of("file-" + index + ".bin", "application/octet-stream", files[index]));
        }
        var result = session.call("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(), declared, author));
        assertThat(result.isError()).isFalse();
        JsonNode data = session.mapper().valueToTree(result.structuredContent()).path("data");
        List<String> uploads = new ArrayList<>();
        List<String> tickets = new ArrayList<>();
        for (JsonNode file : data.path("files")) {
            uploads.add(file.path("uploadId").asString());
            tickets.add(file.path("uploadTicket").asString(null));
        }
        return new Staged(data.path("attachmentId").asString(), uploads, tickets);
    }

    private static String downloadTicket(McpSession session, String author, String attachmentId, int seq) {
        return session.ok("artifact_read", new Read(attachmentId, seq, author), AttachmentOutputs.Download.class)
                .downloadTicket();
    }

    private static HttpResponse<String> post(URI endpoint, @Nullable String ticket, String uploadId, long sequence,
            String sha256, byte[] chunk) throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        String form = field(boundary, "uploadId", uploadId) + field(boundary, "sequence", Long.toString(sequence))
                + field(boundary, "chunkSha256", sha256)
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        var request = HttpRequest.newBuilder(endpoint).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(form),
                        HttpRequest.BodyPublishers.ofByteArray(chunk),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")));
        if (ticket != null) {
            request.header(UPLOAD_HEADER, ticket);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    private static HttpResponse<byte[]> get(URI endpoint, String header, @Nullable String ticket,
            @Nullable String origin)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10)).GET();
        if (ticket != null) {
            request.header(header, ticket);
        }
        if (origin != null) {
            request.header("Origin", origin);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> download(Environment environment, @Nullable String ticket)
            throws IOException, InterruptedException {
        return get(uri(environment, "/attachments/download"), DOWNLOAD_HEADER, ticket, null);
    }

    private static String upload(McpSession session, Environment environment, String author,
            byte[] original) throws IOException, InterruptedException {
        Staged staged = begin(session, author, original);
        var accepted = post(uri(environment, "/attachments/upload-chunk"), staged.tickets().getFirst(),
                staged.uploadIds().getFirst(), 0, AttachmentCalls.sha256(original), original);
        assertThat(accepted.statusCode()).isEqualTo(200);
        return session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class).attachmentId();
    }

    @Test
    @DisplayName("ATA-045: a valid download ticket alone, with no bearer token, downloads the original")
    void aTicketWithoutABearerTokenDownloadsTheOriginal(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-download", "issue");
        byte[] original = body(4096);
        String attachmentId = upload(session, environment, author, original);

        var response = download(environment, downloadTicket(session, author, attachmentId, 0));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.body()).isEqualTo(original);
    }

    @Test
    @DisplayName("ATA-045: a missing, forged, upload or foreign-origin request to the download path is 403 and never echoes the ticket")
    void aDownloadWithoutAValidTicketIsRefused(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-refused", "issue");
        String attachmentId = upload(session, environment, author, body(256));
        String ticket = downloadTicket(session, author, attachmentId, 0);
        String uploadTicket = begin(session, author, body(10)).tickets().getFirst();
        URI endpoint = uri(environment, "/attachments/download");

        assertThat(download(environment, null).statusCode()).isEqualTo(403);
        for (String refused : List.of("tampered." + ticket, ticket + "aaaa", "no-separator", "a".repeat(3000),
                uploadTicket)) {
            var response = download(environment, refused);
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(text(response.body())).doesNotContain(refused);
        }
        assertThat(get(endpoint, DOWNLOAD_HEADER, ticket, "https://evil.example").statusCode()).isEqualTo(403);
        assertThat(get(endpoint, DOWNLOAD_HEADER, ticket, McpTestSettings.ALLOWED_ORIGIN).statusCode()).isEqualTo(200);
        assertThat(get(endpoint, UPLOAD_HEADER, ticket, null).statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("ATA-045: each download ticket is bound to its file, and the author's live grant is checked again at transfer")
    void aDownloadTicketIsBoundToItsFileAndRechecksTheGrant(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-bound", "issue");
        byte[] first = body(300);
        byte[] second = body(500);
        Staged staged = begin(session, author, first, second);
        for (int index = 0; index < 2; index++) {
            byte[] bytes = index == 0 ? first : second;
            assertThat(post(uri(environment, "/attachments/upload-chunk"), staged.tickets().get(index),
                    staged.uploadIds().get(index), 0, AttachmentCalls.sha256(bytes), bytes).statusCode())
                    .isEqualTo(200);
        }
        session.ok("artifact_finish", new Finish(staged.attachmentId(), author), AttachmentOutputs.Finished.class);
        String ticketOfFirst = downloadTicket(session, author, staged.attachmentId(), 0);
        String ticketOfSecond = downloadTicket(session, author, staged.attachmentId(), 1);

        assertThat(download(environment, ticketOfFirst).body()).isEqualTo(first);
        assertThat(download(environment, ticketOfSecond).body()).isEqualTo(second);
        scenario.bean(GrantService.class).revoke(new RevokeCommand(author, scenario.projectId(), null),
                TestOwners.OWNER);
        assertThat(download(environment, ticketOfFirst).statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("ATA-045: an upload ticket alone uploads every chunk of a file, the MCP finish seals it and the original comes back")
    void anUploadTicketWithoutABearerTokenTransfersChunksThatFinishSeals(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-upload", "issue");
        int chunk = org.veridger.application.attachment.AttachmentProperties.CHUNK_BYTES;
        byte[] original = body(chunk + 1000);
        Staged staged = begin(session, author, original);
        String ticket = staged.tickets().getFirst();
        assertThat(ticket).isNotBlank();
        URI endpoint = uri(environment, "/attachments/upload-chunk");
        String uploadId = staged.uploadIds().getFirst();
        byte[] head = java.util.Arrays.copyOfRange(original, 0, chunk);
        byte[] tail = java.util.Arrays.copyOfRange(original, chunk, original.length);

        var first = post(endpoint, ticket, uploadId, 0, AttachmentCalls.sha256(head), head);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(session.mapper().readTree(first.body()).path("received").asLong()).isEqualTo(chunk);
        JsonNode progress = session.mapper().readTree(text(
                get(URI.create(endpoint + "?uploadId=" + uploadId), UPLOAD_HEADER, ticket, null).body()));
        assertThat(progress.path("received").asLong()).isEqualTo(chunk);
        assertThat(progress.path("sequence").asLong()).isEqualTo(1);
        assertThat(progress.path("size").asLong()).isEqualTo(original.length);
        assertThat(progress.path("sha256").asString()).isEqualTo(AttachmentCalls.sha256(original));
        assertThat(post(endpoint, ticket, uploadId, 1, AttachmentCalls.sha256(tail), tail).statusCode())
                .isEqualTo(200);

        var finished = session.ok("artifact_finish", new Finish(staged.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(finished.files()).hasSize(1);
        assertThat(finished.files().getFirst().sha256()).isEqualTo(AttachmentCalls.sha256(original));
        assertThat(download(environment, downloadTicket(session, author, staged.attachmentId(), 0)).body())
                .isEqualTo(original);
    }

    @Test
    @DisplayName("ATA-045: an upload without a valid ticket for that upload is 403: none, forged, a download ticket, another file's")
    void anUploadWithoutAValidTicketIsRefused(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-upload-refused", "issue");
        byte[] first = body(64);
        byte[] second = body(65);
        Staged staged = begin(session, author, first, second);
        String attachmentId = upload(session, environment, author, body(32));
        String downloadTicket = downloadTicket(session, author, attachmentId, 0);
        URI endpoint = uri(environment, "/attachments/upload-chunk");
        String sha = AttachmentCalls.sha256(first);

        assertThat(post(endpoint, null, staged.uploadIds().getFirst(), 0, sha, first).statusCode()).isEqualTo(403);
        for (String refused : List.of("tampered." + staged.tickets().getFirst(), downloadTicket, "x")) {
            var response = post(endpoint, refused, staged.uploadIds().getFirst(), 0, sha, first);
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(response.body()).doesNotContain(refused);
        }
        // the ticket of the second file does not open the first
        assertThat(post(endpoint, staged.tickets().get(1), staged.uploadIds().getFirst(), 0, sha, first)
                .statusCode()).isEqualTo(403);
        // a bearer token is no credential for the transfer
        var bearerOnly = HttpRequest.newBuilder(endpoint).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + McpTestSettings.TOKEN)
                .header("Content-Type", "multipart/form-data; boundary=x")
                .POST(HttpRequest.BodyPublishers.ofString("--x--\r\n")).build();
        assertThat(http.send(bearerOnly, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        assertThat(get(URI.create(endpoint + "?uploadId=" + staged.uploadIds().getFirst()), UPLOAD_HEADER, null, null)
                .statusCode()).isEqualTo(403);
        assertThat(get(URI.create(endpoint + "?uploadId=" + staged.uploadIds().get(1)), UPLOAD_HEADER,
                staged.tickets().getFirst(), null).statusCode()).isEqualTo(403);
        assertThat(post(endpoint, staged.tickets().getFirst(), staged.uploadIds().getFirst(), 0, sha, first)
                .statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("ATA-045: a chunk that fails the checks of the upload is refused: wrong chunk hash, wrong order, too many bytes, empty")
    void theUploadChecksSurviveTheTicketTransport(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-upload-checks", "issue");
        byte[] original = new byte[] {0, 1, -1, 10};
        Staged staged = begin(session, author, original);
        String ticket = staged.tickets().getFirst();
        String uploadId = staged.uploadIds().getFirst();
        URI endpoint = uri(environment, "/attachments/upload-chunk");
        String sha = AttachmentCalls.sha256(original);

        var mismatch = post(endpoint, ticket, uploadId, 0, AttachmentCalls.sha256(new byte[] {2}), original);
        assertThat(mismatch.statusCode()).isEqualTo(409);
        assertThat(session.mapper().readTree(mismatch.body()).path("code").asString()).isEqualTo("CHUNK_HASH_MISMATCH");
        assertThat(post(endpoint, ticket, uploadId, 2, sha, original).statusCode()).isEqualTo(409);
        byte[] oversized = new byte[] {0, 1, -1, 10, 11};
        assertThat(post(endpoint, ticket, uploadId, 0, AttachmentCalls.sha256(oversized), oversized).statusCode())
                .isEqualTo(409);
        assertThat(post(endpoint, ticket, uploadId, 0, sha, new byte[0]).statusCode()).isEqualTo(400);
        var accepted = post(endpoint, ticket, uploadId, 0, sha, original);
        assertThat(accepted.statusCode()).isEqualTo(200);
        assertThat(post(endpoint, ticket, uploadId, 0, sha, original).body()).isEqualTo(accepted.body());
    }

    @Test
    @DisplayName("ATA-045: the author's live grant is checked again at every chunk: a revoked author's ticket is refused")
    void aRevokedAuthorCannotUploadWithAnIssuedTicket(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("ticket-upload-revoked", "issue");
        byte[] original = body(40);
        Staged staged = begin(session, author, original);
        scenario.bean(GrantService.class).revoke(new RevokeCommand(author, scenario.projectId(), null),
                TestOwners.OWNER);

        var response = post(uri(environment, "/attachments/upload-chunk"), staged.tickets().getFirst(),
                staged.uploadIds().getFirst(), 0, AttachmentCalls.sha256(original), original);

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("ATA-045: the MCP endpoint and every other path still need the bearer token")
    void theBearerChainIsUnchanged(McpSession session, Scenario scenario, @Autowired Environment environment)
            throws Exception {
        String author = scenario.actorWith("ticket-regression", "issue");
        String ticket = begin(session, author, body(8)).tickets().getFirst();
        var noBearer = HttpRequest.newBuilder(uri(environment, "/mcp")).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .header(UPLOAD_HEADER, ticket)
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .build();
        assertThat(http.send(noBearer, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        var wrongBearer = HttpRequest.newBuilder(uri(environment, "/mcp")).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer wrong")
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .build();
        assertThat(http.send(wrongBearer, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        var other = HttpRequest.newBuilder(uri(environment, "/attachments/other")).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .header(DOWNLOAD_HEADER, ticket).GET().build();
        assertThat(http.send(other, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
    }
}
