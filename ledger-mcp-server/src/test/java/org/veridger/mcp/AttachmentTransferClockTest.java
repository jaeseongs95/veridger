// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import org.veridger.attestation.ProductVersion;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.BeginFile;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;

/**
 * The expiries of the transfer, with a clock of the test that is moved after the signed MCP calls (a moved clock would make
 * their host attestations stale, so every MCP call is made before the clock moves and every transfer after it): an expired
 * ticket is 403, and an upload session that went idle while its ticket is still valid is 409 {@code ARTIFACT_EXPIRED}.
 */
@McpServerTest
@Import(AttachmentTransferClockTest.MovableClock.class)
class AttachmentTransferClockTest {

    /** A clock of the test: the system clock plus an offset that a test sets and always puts back. */
    static final class OffsetClock extends Clock {

        private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);

        void advance(Duration by) {
            offset.set(offset.get().plus(by));
        }

        void reset() {
            offset.set(Duration.ZERO);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(offset.get());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class MovableClock {

        @Bean
        @Primary
        OffsetClock offsetClock() {
            return new OffsetClock();
        }
    }

    @AfterEach
    void putTheClockBack(@Autowired OffsetClock clock) {
        clock.reset();
    }

    private static URI uri(Environment environment, String path) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + path);
    }

    private record Staged(String attachmentId, String uploadId, String ticket) {
    }

    private static Staged begin(McpSession session, String author, byte[] file) {
        var result = session.call("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(),
                List.of(BeginFile.of("file.bin", "application/octet-stream", file)), author));
        assertThat(result.isError()).isFalse();
        JsonNode data = session.mapper().valueToTree(result.structuredContent()).path("data");
        JsonNode entry = data.path("files").get(0);
        return new Staged(data.path("attachmentId").asString(), entry.path("uploadId").asString(),
                entry.path("uploadTicket").asString());
    }

    private static HttpResponse<String> post(HttpClient http, URI endpoint, Staged staged, long sequence, byte[] chunk)
            throws Exception {
        String boundary = UUID.randomUUID().toString();
        String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"uploadId\"\r\n\r\n" + staged.uploadId()
                + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"sequence\"\r\n\r\n" + sequence
                + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"chunkSha256\"\r\n\r\n"
                + AttachmentCalls.sha256(chunk) + "\r\n--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        return http.send(HttpRequest.newBuilder(endpoint).header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-Veridger-Upload", staged.ticket())
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(head),
                        HttpRequest.BodyPublishers.ofByteArray(chunk),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("an upload session that went idle is 409 ARTIFACT_EXPIRED while its ticket is still valid; past the ticket expiry it is 403")
    void aSessionThatWentIdleIsExpiredAndATicketPastItsExpiryIsForbidden(McpSession session, Scenario scenario,
            @Autowired Environment environment, @Autowired OffsetClock clock) throws Exception {
        String author = scenario.actorWith("clock-session", "issue");
        byte[] file = {1, 2, 3};
        Staged staged = begin(session, author, file);
        Staged other = begin(session, author, new byte[] {9, 9});
        URI endpoint = uri(environment, "/attachments/upload-chunk");
        try (HttpClient http = HttpClient.newHttpClient()) {
            clock.advance(Duration.ofMinutes(11));
            var idle = post(http, endpoint, staged, 0, file);
            assertThat(idle.statusCode()).isEqualTo(409);
            assertThat(idle.body()).contains("ARTIFACT_EXPIRED");

            clock.advance(Duration.ofMinutes(60));
            var past = post(http, endpoint, other, 0, new byte[] {9, 9});
            assertThat(past.statusCode()).isEqualTo(403);
            assertThat(past.body()).doesNotContain(other.ticket());
        }
    }

    @Test
    @DisplayName("a download ticket is good for five minutes: 200 before, 403 after")
    void aDownloadTicketExpiresAfterFiveMinutes(McpSession session, Scenario scenario,
            @Autowired Environment environment, @Autowired OffsetClock clock) throws Exception {
        String author = scenario.actorWith("clock-download", "issue");
        byte[] file = {4, 5, 6};
        Staged staged = begin(session, author, file);
        try (HttpClient http = HttpClient.newHttpClient()) {
            assertThat(post(http, uri(environment, "/attachments/upload-chunk"), staged, 0, file).statusCode())
                    .isEqualTo(200);
            session.ok("artifact_finish", new Finish(staged.attachmentId(), author), AttachmentOutputs.Finished.class);
            String ticket = session.ok("artifact_read", new Read(staged.attachmentId(), 0, author),
                    AttachmentOutputs.Download.class).downloadTicket();
            HttpRequest request = HttpRequest.newBuilder(uri(environment, "/attachments/download")).header("X-Veridger-Client-Version", ProductVersion.current().text())
                    .header("X-Veridger-Download", ticket).timeout(Duration.ofSeconds(10)).GET().build();

            clock.advance(Duration.ofMinutes(4));
            assertThat(http.send(request, HttpResponse.BodyHandlers.ofByteArray()).statusCode()).isEqualTo(200);
            clock.advance(Duration.ofMinutes(2));
            assertThat(http.send(request, HttpResponse.BodyHandlers.ofByteArray()).statusCode()).isEqualTo(403);
        }
    }
}
