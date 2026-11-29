// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.BeginFile;
import org.veridger.mcp.support.AttachmentCalls.Chunk;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.AttachmentCalls.Status;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import tools.jackson.core.type.TypeReference;

/**
 * ATA-001, ATA-032, and bundle round-trip tests through the real MCP server and tools.
 */
@McpServerTest
class AttachmentToolsTest {

    private static final int CHUNK = AttachmentProperties.CHUNK_BYTES;
    private static final int FULL_CHUNK_TEXT = 349_528;

    private static byte[] textBody(int length) {
        StringBuilder text = new StringBuilder(length + 64);
        for (int line = 0; text.length() < length; line++) {
            text.append("line ").append(line).append(": evidence of the review\n");
        }
        return text.substring(0, length).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] slice(byte[] body, int number) {
        int from = number * CHUNK;
        return Arrays.copyOfRange(body, from, Math.min(body.length, from + CHUNK));
    }

    private static String ascii(byte[] bytes) {
        return StandardCharsets.ISO_8859_1.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String upload(McpSession session, String author, String mediaType, byte[] body) {
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.bin", mediaType, body, author),
                AttachmentOutputs.Begun.class);
        String uploadId = begun.files().getFirst().uploadId();
        for (int number = 0; number * CHUNK < body.length; number++) {
            session.ok("artifact_chunk", Chunk.of(uploadId, number, slice(body, number), author),
                    AttachmentOutputs.Received.class);
        }
        return session.ok("artifact_finish", new Finish(begun.attachmentId(), author),
                AttachmentOutputs.Finished.class).attachmentId();
    }

    private static AttachmentOutputs.Download plan(McpSession session, String author, String attachmentId) {
        return session.ok("artifact_read", Read.of(attachmentId, author), AttachmentOutputs.Download.class);
    }

    @Test
    void ticketDownloadReturnsBase64MatchingItsDeclaredSchemaWithoutHostStamp(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("chunk-download", "issue");
        byte[] original = new byte[] {0, 1, 2, 3, -1, -128, 42};
        String attachment = upload(session, author, "application/octet-stream", original);
        var ticket = plan(session, author, attachment);
        var result = session.callUnsigned("artifact_download_chunk",
                Map.of("downloadTicket", ticket.downloadTicket(), "offsetBytes", 0, "maxBytes", 262_144));
        assertThat(result.isError()).isFalse();
        var wire = session.mapper().valueToTree(result.structuredContent()).path("data");
        assertThat(wire.path("data").isString()).isTrue();
        assertThat(Base64.getDecoder().decode(wire.path("data").asString())).isEqualTo(original);
        assertThat(wire.path("size").asInt()).isEqualTo(original.length);
        assertThat(wire.path("offsetBytes").asLong()).isZero();
        assertThat(wire.path("totalBytes").asLong()).isEqualTo(original.length);
    }

    private static Set<Path> filesOf(Path directory) {
        try (Stream<Path> walk = Files.walk(directory)) {
            return new HashSet<>(walk.filter(Files::isRegularFile).toList());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Test
    @DisplayName("ATA-001: begin, three chunks, finish, status and read through the server")
    void aBodyOfThreeChunksIsUploadedAndReadBack(McpSession session, Scenario scenario, @Autowired Clock clock,
            @Autowired Environment environment) {
        String author = scenario.actorWith("ata1", "issue");
        byte[] body = textBody(600 * 1024);
        Path directory = Path.of(environment.getRequiredProperty(McpTestSettings.ATTACHMENTS_DIRECTORY));
        Set<Path> before = filesOf(directory);
        Begin begin = Begin.of(UUID.randomUUID().toString(), "review.md", "text/markdown", body, author);

        AttachmentOutputs.Begun begun = session.ok("artifact_begin", begin, AttachmentOutputs.Begun.class);
        assertThat(begun.maxChunkBytes()).isEqualTo(CHUNK);
        assertThat(begun.expiresAt()).isAfter(clock.instant());
        assertThat(begun.files()).hasSize(1);
        String uploadId = begun.files().getFirst().uploadId();
        // same operationKey with same files returns the same attachmentId and uploadIds
        assertThat(session.ok("artifact_begin", begin, AttachmentOutputs.Begun.class)).isEqualTo(begun);

        long received = 0;
        for (int number = 0; number < 3; number++) {
            byte[] bytes = slice(body, number);
            received += bytes.length;
            assertThat(session.ok("artifact_chunk", Chunk.of(uploadId, number, bytes, author),
                    AttachmentOutputs.Received.class)).isEqualTo(new AttachmentOutputs.Received(number, received));
        }
        assertThat(session.ok("artifact_chunk", Chunk.of(uploadId, 2, slice(body, 2), author),
                AttachmentOutputs.Received.class)).isEqualTo(new AttachmentOutputs.Received(2, received));
        assertThat(session.failed("artifact_chunk", Chunk.of(uploadId, 0, slice(body, 0), author)).code())
                .isEqualTo("ARTIFACT_CHUNK_CONFLICT");
        Chunk wrong = new Chunk(uploadId, 3L, Chunk.of(uploadId, 3, new byte[] {1}, author).data(),
                AttachmentCalls.sha256(new byte[] {2}), author);
        assertThat(session.failed("artifact_chunk", wrong).code()).isEqualTo("CHUNK_HASH_MISMATCH");

        AttachmentOutputs.Status open = session.ok("artifact_status", Status.ofUpload(uploadId, author),
                AttachmentOutputs.Status.class);
        assertThat(open.kind()).isEqualTo("upload");
        assertThat(open.uploadId()).isEqualTo(uploadId);
        assertThat(open.attachmentId()).isEqualTo(begun.attachmentId());
        assertThat(open.seq()).isZero();
        assertThat(open.state()).isEqualTo("STAGING");
        assertThat(open.received()).isEqualTo(body.length);
        assertThat(open.sequence()).isEqualTo(3L);
        assertThat(open.expiresAt()).isNotNull();

        AttachmentOutputs.Finished finished = session.ok("artifact_finish", new Finish(begun.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(finished.attachmentId()).isEqualTo(begun.attachmentId());
        assertThat(finished.files()).containsExactly(
                new AttachmentOutputs.KeptFile(0, "review.md", "text/markdown", body.length,
                        AttachmentCalls.sha256(body)));
        assertThat(session.ok("artifact_finish", new Finish(begun.attachmentId(), author),
                AttachmentOutputs.Finished.class)).isEqualTo(finished);

        CallToolResult statusResult = session.call("artifact_status",
                Status.ofAttachment(finished.attachmentId(), author));
        assertThat(statusResult.isError()).isFalse();
        Map<String, Object> envelope = session.mapper().convertValue(statusResult.structuredContent(),
                new TypeReference<Map<String, Object>>() {
                });
        assertThat(envelope.keySet()).containsExactlyInAnyOrder("schemaVersion", "ok", "data", "error");
        @SuppressWarnings("unchecked")
        Map<String, Object> wire = (Map<String, Object>) envelope.get("data");
        assertThat(wire.keySet()).containsExactlyInAnyOrder("kind", "attachmentId", "state", "files");
        AttachmentOutputs.Status kept = session.read(statusResult, AttachmentOutputs.Status.class);
        assertThat(kept.kind()).isEqualTo("attachment");
        assertThat(kept.state()).isEqualTo("COMPLETED");
        assertThat(kept.files()).isEqualTo(finished.files());

        CallToolResult download = session.call("artifact_read", Read.of(finished.attachmentId(), author));
        var payload = session.mapper().valueToTree(download.structuredContent()).path("data");
        assertThat(payload.has("data")).isFalse();
        assertThat(payload.has("text")).isFalse();
        assertThat(McpSession.text(download)).doesNotContain("evidence of the review");
        AttachmentOutputs.Download plan = session.read(download, AttachmentOutputs.Download.class);
        assertThat(plan.seq()).isZero();
        assertThat(plan.size()).isEqualTo(body.length);
        assertThat(plan.mediaType()).isEqualTo("text/markdown");
        assertThat(plan.fileName()).isEqualTo("review.md");
        assertThat(plan.sha256()).isEqualTo(AttachmentCalls.sha256(body));
        assertThat(plan.expiresAt()).isAfter(clock.instant());
        assertThat(plan.downloadTicket()).isNotBlank();

        Set<Path> added = filesOf(directory);
        added.removeAll(before);
        assertThat(added).hasSize(1).allSatisfy(file -> {
            assertThat(file.getFileName().toString()).doesNotContain(".").doesNotContain("review");
            assertThat(ascii(read(file))).doesNotContain("evidence of the review");
        });
    }

    @Test
    @DisplayName("ATA-044: multi-file bundle via MCP tools supports unsigned uploadId-capability chunks/status and reads both files by seq")
    void multiFileBundleAndUploadIdCapabilityRoundTrip(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("ata44", "issue");
        byte[] doc = "bundle primary review\n".getBytes(StandardCharsets.UTF_8);
        byte[] raw = new byte[] {1, 2, 3, 4, 5};
        Begin begin = Begin.ofBundle(UUID.randomUUID().toString(), List.of(
                BeginFile.of("review.md", "text/markdown", doc),
                BeginFile.of("trace.bin", "application/octet-stream", raw)), author);

        AttachmentOutputs.Begun begun = session.ok("artifact_begin", begin, AttachmentOutputs.Begun.class);
        assertThat(begun.files()).hasSize(2);
        String u0 = begun.files().get(0).uploadId();
        String u1 = begun.files().get(1).uploadId();

        // Call artifact_status and artifact_chunk WITHOUT _hostAttestation (simulating external attachments-send CLI)
        AttachmentOutputs.Status s0 = session.read(session.callUnsigned("artifact_status",
                Status.ofUpload(u0, null)), AttachmentOutputs.Status.class);
        assertThat(s0.kind()).isEqualTo("upload");
        assertThat(s0.seq()).isZero();
        session.callUnsigned("artifact_chunk", Chunk.of(u0, 0, doc, null));
        session.callUnsigned("artifact_chunk", Chunk.of(u1, 0, raw, null));

        AttachmentOutputs.Finished finished = session.ok("artifact_finish", new Finish(begun.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(finished.files()).hasSize(2);

        AttachmentOutputs.Download p0 = plan(session, author, begun.attachmentId());
        AttachmentOutputs.Download p1 = session.ok("artifact_read",
                new Read(begun.attachmentId(), 1, author), AttachmentOutputs.Download.class);
        assertThat(p0.fileName()).isEqualTo("review.md");
        assertThat(p0.sha256()).isEqualTo(AttachmentCalls.sha256(doc));
        assertThat(p1.fileName()).isEqualTo("trace.bin");
        assertThat(p1.seq()).isEqualTo(1);
        assertThat(p1.sha256()).isEqualTo(AttachmentCalls.sha256(raw));
        assertThat(p0.downloadTicket()).isNotEqualTo(p1.downloadTicket());
    }

    @Test
    void multipartTransferUsesTheSameStagingAndControlPlane(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws IOException, InterruptedException {
        String author = scenario.actorWith("multipart", "issue");
        byte[] body = new byte[] {0, 1, -1, 10};
        String checksum = AttachmentCalls.sha256(body);
        var begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "test.bin", "application/octet-stream", body, author),
                AttachmentOutputs.Begun.class);
        String uploadId = begun.files().getFirst().uploadId();
        URI endpoint = URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port")
                + "/attachments/upload-chunk");
        try (HttpClient http = HttpClient.newHttpClient()) {
            assertThat(postChunk(http, endpoint, uploadId, checksum, body, false).statusCode()).isEqualTo(401);
            assertThat(postChunk(http, endpoint, UUID.randomUUID().toString(), checksum, body, true).statusCode())
                    .isEqualTo(404);
            assertThat(postChunk(http, endpoint, uploadId, checksum, new byte[0], true).statusCode()).isEqualTo(400);
            var conflict = postChunk(http, endpoint, uploadId, AttachmentCalls.sha256(new byte[] {2}), body, true);
            assertThat(conflict.statusCode()).isEqualTo(409);
            assertThat(session.mapper().readTree(conflict.body()).path("code").asString()).isEqualTo("CHUNK_HASH_MISMATCH");
            var accepted = postChunk(http, endpoint, uploadId, checksum, body, true);
            assertThat(accepted.statusCode()).isEqualTo(200);
            assertThat(session.mapper().readTree(accepted.body()).path("received").asInt()).isEqualTo(body.length);
            assertThat(postChunk(http, endpoint, uploadId, checksum, body, true).body()).isEqualTo(accepted.body());
        }
        var finished = session.ok("artifact_finish", new Finish(begun.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        assertThat(finished.files()).containsExactly(
                new AttachmentOutputs.KeptFile(0, "test.bin", "application/octet-stream", body.length, checksum));
    }

    private static HttpResponse<String> postChunk(HttpClient http, URI endpoint, String uploadId, String sha256,
            byte[] body, boolean authenticated) throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        String form = multipartField(boundary, "uploadId", uploadId)
                + multipartField(boundary, "sequence", "0")
                + multipartField(boundary, "chunkSha256", sha256)
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(form),
                        HttpRequest.BodyPublishers.ofByteArray(body),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")));
        if (authenticated) {
            request.header("Authorization", "Bearer " + McpTestSettings.TOKEN);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String multipartField(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n";
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Test
    @DisplayName("ATA-001: a full chunk (262144 bytes, 349528 characters of base64) is inside the default request limit of the server")
    void aFullChunkFitsTheRequestLimit(McpSession session, Scenario scenario, @Autowired LedgerMcpProperties properties) {
        String author = scenario.actorWith("ata1l", "issue");
        byte[] body = textBody(CHUNK);
        Chunk full = Chunk.of("00000000-0000-0000-0000-000000000000", 0, body, author);

        assertThat(full.data()).hasSize(FULL_CHUNK_TEXT);
        assertThat(properties.maxRequestSize().toBytes()).isGreaterThan(FULL_CHUNK_TEXT + 4096L);
        String attachmentId = upload(session, author, "text/plain", body);
        assertThat(plan(session, author, attachmentId).size()).isEqualTo(CHUNK);
    }

    @Test
    @DisplayName("ATA-032: begin without an operationKey, and with an empty one, is VALIDATION_FAILED at the path operationKey")
    void beginNeedsAnOperationKey(McpSession session, Scenario scenario, @Autowired AttachmentProperties properties) {
        String author = scenario.actorWith("ata32", "issue");
        byte[] body = textBody(100);
        Begin begin = Begin.of(null, "a.txt", "text/plain", body, author);

        for (int round = 0; round <= properties.maxOpenPerOwner(); round++) {
            ToolError missing = session.failed("artifact_begin", begin);
            assertThat(missing.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(missing.issues()).extracting(ToolError.Issue::path).containsExactly("operationKey");
            ToolError empty = session.failed("artifact_begin", begin.withOperationKey(""));
            assertThat(empty.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(empty.issues()).extracting(ToolError.Issue::path).containsExactly("operationKey");
        }
        for (int open = 0; open < properties.maxOpenPerOwner(); open++) {
            session.ok("artifact_begin", begin.withOperationKey("key-" + open), AttachmentOutputs.Begun.class);
        }
    }

    @Test
    @DisplayName("ATA-032: chunk and finish enforce owner isolation when attested, and finish requires attachmentId")
    void chunkAndFinishAreBoundToTheUpload(McpSession session, Scenario scenario) {
        String owner = scenario.actorWith("ata32o", "issue");
        String other = scenario.actorWith("ata32x", "issue");
        byte[] body = textBody(100);
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "a.txt", "text/plain", body, owner), AttachmentOutputs.Begun.class);

        assertThat(session.failed("artifact_chunk", Chunk.of(begun.files().getFirst().uploadId(), 0, body, other)).code())
                .isEqualTo("ARTIFACT_NOT_FOUND");
        assertThat(session.failed("artifact_finish", new Finish(begun.attachmentId(), other)).code())
                .isEqualTo("ARTIFACT_NOT_FOUND");
        ToolError missing = session.failed("artifact_finish", new Finish(null, owner));
        assertThat(missing.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(missing.issues()).extracting(ToolError.Issue::path).containsExactly("attachmentId");
    }

    @Test
    @DisplayName("ATA-020: an argument the tool does not declare is refused; status needs exactly one of uploadId and attachmentId; "
            + "a purpose other than evidence is ARTIFACT_UNSUPPORTED_PURPOSE")
    void theBindingRefusesWhatTheContractDoesNot(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("ata20", "issue");
        String id = UUID.randomUUID().toString();

        ToolError unknown = session.failed("artifact_finish",
                Args.from(session.mapper(), new Finish(id, author)).with("path", "/etc/passwd"));
        assertThat(unknown.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(unknown.issues()).extracting(ToolError.Issue::path).containsExactly("path");

        for (Status neither : List.of(new Status(null, null, author), new Status(id, id, author))) {
            ToolError error = session.failed("artifact_status", neither);
            assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(error.issues()).extracting(ToolError.Issue::path).containsExactly("uploadId");
            assertThat(error.issues().getFirst().reason()).contains("exactly one of");
        }
        Begin begin = Begin.of(UUID.randomUUID().toString(), "a.txt", "text/plain", textBody(10), author);
        assertThat(session.failed("artifact_begin", begin.withPurpose("upload")).code())
                .isEqualTo("ARTIFACT_UNSUPPORTED_PURPOSE");
        session.ok("artifact_begin", begin.withPurpose("evidence"), AttachmentOutputs.Begun.class);
    }

    @Test
    void downloadRequiresTicketAndBearerAndRechecksLiveAccess(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String author = scenario.actorWith("download-authorization", "issue");
        byte[] body = textBody(128);
        String attachmentId = upload(session, author, "text/plain", body);
        var plan = plan(session, author, attachmentId);
        int port = environment.getRequiredProperty("local.server.port", Integer.class);
        URI endpoint = URI.create("http://localhost:" + port + "/attachments/download");
        try (HttpClient http = HttpClient.newHttpClient()) {
            assertThat(get(http, endpoint, plan.downloadTicket(), false).statusCode()).isEqualTo(401);
            assertThat(get(http, endpoint, null, true).statusCode()).isEqualTo(403);
            assertThat(get(http, endpoint, "tampered." + plan.downloadTicket(), true).statusCode()).isEqualTo(403);
            var response = get(http, endpoint, plan.downloadTicket(), true);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(response.body()).isEqualTo(body);
            scenario.bean(GrantService.class).revoke(new RevokeCommand(author, scenario.projectId(), null), TestOwners.OWNER);
            assertThat(get(http, endpoint, plan.downloadTicket(), true).statusCode()).isEqualTo(403);
        }
    }

    private static HttpResponse<byte[]> get(HttpClient http, URI endpoint, String ticket, boolean authenticated)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(10)).GET();
        if (ticket != null) {
            request.header("X-Veridger-Download", ticket);
        }
        if (authenticated) {
            request.header("Authorization", "Bearer " + McpTestSettings.TOKEN);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void artifactReadRejectsInlineContentFields(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("read-plan", "issue");
        String attachmentId = upload(session, author, "text/plain", textBody(64));
        ToolError legacyPage = session.failed("artifact_read",
                Args.from(session.mapper(), Read.of(attachmentId, author)).with("maxBytes", 64));
        assertThat(legacyPage.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(legacyPage.issues()).extracting(ToolError.Issue::path).containsExactly("maxBytes");
        ToolError inlineText = session.failed("artifact_read",
                Args.from(session.mapper(), Read.of(attachmentId, author)).with("fields", List.of("text")));
        assertThat(inlineText.code()).isEqualTo("VALIDATION_FAILED");
    }
}
