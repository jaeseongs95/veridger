// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.veridger.attestation.ProductVersion;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.BeginFile;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import tools.jackson.databind.JsonNode;

/**
 * CMP-10: the two transfer paths of the running server serve a client of its own major version only: a request without the
 * version header (a client before 15.0.0) or with another major version is answered 400 with the code
 * {@code CLIENT_VERSION_UNSUPPORTED} and the major version of the server, after the ticket was proven and before anything
 * of the transfer was stored; a client of the same major version and another minor or patch version is served.
 */
@McpServerTest
class TransferClientVersionHttpTest {

    private static final String VERSION_HEADER = "X-Veridger-Client-Version";
    private static final String UPLOAD_HEADER = "X-Veridger-Upload";
    private static final String UPLOAD_PATH = "/attachments/upload-chunk";
    private static final ProductVersion SERVER = ProductVersion.current();

    private static HttpClient http;

    @BeforeAll
    static void openClient() {
        http = HttpClient.newHttpClient();
    }

    @AfterAll
    static void closeClient() {
        http.close();
    }

    private record Staged(String uploadId, String ticket) {
    }

    private static Staged begin(McpSession session, String author, byte[] file) {
        var result = session.call("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(),
                List.of(BeginFile.of("file.bin", "application/octet-stream", file)), author));
        assertThat(result.isError()).isFalse();
        JsonNode entry = session.mapper().valueToTree(result.structuredContent()).path("data").path("files").get(0);
        return new Staged(entry.path("uploadId").asString(), entry.path("uploadTicket").asString());
    }

    private static URI uri(Environment environment, String path) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + path);
    }

    private static HttpResponse<String> progress(URI endpoint, String ticket, @Nullable String version)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(10)).GET()
                .header(UPLOAD_HEADER, ticket);
        if (version != null) {
            request.header(VERSION_HEADER, version);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> chunk(URI endpoint, Staged staged, byte[] bytes,
            @Nullable String version)
            throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        String form = field(boundary, "uploadId", staged.uploadId()) + field(boundary, "sequence", "0")
                + field(boundary, "chunkSha256", AttachmentCalls.sha256(bytes)) + "--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary).header(UPLOAD_HEADER, staged.ticket())
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(form),
                        HttpRequest.BodyPublishers.ofByteArray(bytes),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")));
        if (version != null) {
            request.header(VERSION_HEADER, version);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    private static void requireRefused(McpSession session, HttpResponse<String> response, String client) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        JsonNode problem = session.mapper().readTree(response.body());
        assertThat(problem.path("code").asString()).isEqualTo("CLIENT_VERSION_UNSUPPORTED");
        assertThat(problem.path("serverMajor").asInt()).isEqualTo(SERVER.major());
        assertThat(problem.path("detail").asString()).contains(client, SERVER.major() + ".x");
    }

    @Test
    @DisplayName("CMP-10 an upload progress or chunk without the version header or of another major version is 400 CLIENT_VERSION_UNSUPPORTED with the server major, and nothing is stored; the same major with another minor or patch is served")
    void onlyTheSameMajorIsServed(McpSession session, Scenario scenario, @Autowired Environment environment)
            throws Exception {
        String author = scenario.actorWith("transfer-version", "issue");
        byte[] file = {1, 2, 3};
        Staged staged = begin(session, author, file);
        URI status = uri(environment, UPLOAD_PATH + "?uploadId=" + staged.uploadId());
        URI upload = uri(environment, UPLOAD_PATH);
        String older = new ProductVersion(Math.max(0, SERVER.major() - 1), 99, 0).text();
        String newer = new ProductVersion(SERVER.major() + 1, 0, 0).text();

        requireRefused(session, progress(status, staged.ticket(), null), "<15.0.0");
        requireRefused(session, progress(status, staged.ticket(), newer), newer);
        requireRefused(session, chunk(upload, staged, file, null), "<15.0.0");
        requireRefused(session, chunk(upload, staged, file, older), older);

        String sameMajor = new ProductVersion(SERVER.major(), SERVER.minor() + 1, SERVER.patch() + 1).text();
        HttpResponse<String> served = progress(status, staged.ticket(), sameMajor);
        assertThat(served.statusCode()).as(served.body()).isEqualTo(200);
        assertThat(session.mapper().readTree(served.body()).path("received").asLong()).as("the refused chunks stored nothing")
                .isZero();
        HttpResponse<String> stored = chunk(upload, staged, file, new ProductVersion(SERVER.major(), 0, 0).text());
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }

    @Test
    @DisplayName("CMP-10 a request without a valid ticket is 403 whatever its version header, and names nothing of the server")
    void theTicketComesFirst(@Autowired Environment environment) throws Exception {
        HttpResponse<String> refused = progress(uri(environment, UPLOAD_PATH + "?uploadId=x"), "garbage.ticket", null);
        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(refused.body()).doesNotContain("serverMajor").doesNotContain("CLIENT_VERSION_UNSUPPORTED");
    }
}
