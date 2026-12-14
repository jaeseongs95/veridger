// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.seed.InstallDefaults;
import org.veridger.cli.seed.PackagedSeed;
import org.veridger.cli.support.TransferTestServer;
import org.veridger.cli.support.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class TestUploadClientBoundaryTest {

    private static final String TICKET = "secret-upload-ticket.signature";

    @TempDir
    Path tmp;

    private TestUploadClient client() {
        return new TestUploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                JsonMapper.builder().build());
    }

    private static String progressJson(String id, String state, long size, String sha, long received, int seq) {
        return "{\"ingestId\":\"" + id + "\",\"state\":\"" + state + "\",\"size\":" + size
                + ",\"sha256\":\"" + sha + "\",\"received\":" + received + ",\"sequence\":" + seq + "}";
    }

    @Test
    void stagingToStringOmitsTicketAndNonStagedSendShortCircuits() throws Exception {
        byte[] content = "result-bytes".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("results.ndjson"), content);
        String id = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        TestUploadClient.Staging staging = new TestUploadClient.Staging(id, content.length, sha, TICKET, null);

        assertThat(staging.toString()).contains(id).doesNotContain(TICKET);

        try (TransferTestServer server = TransferTestServer.start(req -> Reply.json(200,
                progressJson(id, "PARSED", content.length, sha, content.length, 1)))) {
            TestUploadClient.Progress progress = client().send(file, staging, server.url());
            assertThat(progress.state()).isEqualTo("PARSED");
            assertThat(server.requests()).noneMatch(req -> "POST".equals(req.method()));
        }
    }

    @Test
    void rejectsInvalidProgressResponsesOversizedEmptyAndMalformedBodies() throws Exception {
        byte[] content = "hello-world".getBytes(StandardCharsets.UTF_8);
        String id = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        TestUploadClient.Staging staging = new TestUploadClient.Staging(id, content.length, sha, TICKET, null);

        List<String> invalidProgressBodies = List.of(
                progressJson(UUID.randomUUID().toString(), "STAGED", content.length, sha, 0, 0),
                progressJson(id, "STAGED", content.length + 1, sha, 0, 0),
                progressJson(id, "STAGED", content.length, "0".repeat(64), 0, 0),
                progressJson(id, "STAGED", content.length, sha, -1, 0),
                progressJson(id, "STAGED", content.length, sha, content.length + 1, 0),
                progressJson(id, "STAGED", content.length, sha, 0, -1));
        for (String body : invalidProgressBodies) {
            try (TransferTestServer server = TransferTestServer.start(req -> Reply.json(200, body))) {
                assertThatThrownBy(() -> client().progress(staging, server.url()))
                        .isInstanceOfSatisfying(FailureException.class,
                                e -> assertThat(e.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED));
            }
        }

        // Oversized answer (> 65536 bytes).
        byte[] oversized = new byte[65_540];
        java.util.Arrays.fill(oversized, (byte) ' ');
        try (TransferTestServer server = TransferTestServer.start(req -> Reply.of(200, oversized))) {
            assertThatThrownBy(() -> client().progress(staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class,
                            e -> assertThat(e.arguments()).contains("AnswerTooLarge"));
        }

        // JSON null -> EmptyAnswer.
        try (TransferTestServer server = TransferTestServer.start(req -> Reply.json(200, "null"))) {
            assertThatThrownBy(() -> client().progress(staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class,
                            e -> assertThat(e.arguments()).contains("EmptyAnswer"));
        }

        // Malformed JSON -> JacksonException wrapped in FailureException with original cause preserved.
        try (TransferTestServer server = TransferTestServer.start(req -> Reply.json(200, "{broken"))) {
            assertThatThrownBy(() -> client().progress(staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(e.getCause()).isInstanceOf(JacksonException.class);
                    });
        }
    }

    @Test
    void detectsBadChunkAckDeletedFileTruncatedFileAndMidUploadModification() throws Exception {
        byte[] content = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        String id = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        TestUploadClient.Staging staging = new TestUploadClient.Staging(id, content.length, sha, TICKET, null);

        // 1. Bad chunk acknowledgement (sequence did not advance or received count mismatched).
        Path fAck = Files.write(tmp.resolve("ack.ndjson"), content);
        for (String badAck : List.of(
                progressJson(id, "STAGED", content.length, sha, content.length, 0),
                progressJson(id, "STAGED", content.length, sha, content.length - 1, 1))) {
            try (TransferTestServer server = TransferTestServer.start(req -> "GET".equals(req.method())
                    ? Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0))
                    : Reply.json(200, badAck))) {
                assertThatThrownBy(() -> client().send(fAck, staging, server.url()))
                        .isInstanceOfSatisfying(FailureException.class,
                                e -> assertThat(e.arguments()).contains("InvalidChunkAcknowledgement"));
            }
        }

        // 2. File deleted between GET progress and FileChannel.open -> IOException -> TESTS_UPLOAD_MISMATCH.
        Path fVanish = Files.write(tmp.resolve("vanish.ndjson"), content);
        try (TransferTestServer server = TransferTestServer.start(req -> {
            try {
                Files.deleteIfExists(fVanish);
            } catch (IOException io) {
                throw new UncheckedIOException(io);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
        })) {
            assertThatThrownBy(() -> client().send(fVanish, staging, server.url()))
                    .isInstanceOfSatisfying(UsageException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.TESTS_UPLOAD_MISMATCH);
                        assertThat(e.getCause()).isInstanceOf(IOException.class);
                    });
        }

        // 3. File truncated before chunk read -> readAt hits EOF -> TESTS_UPLOAD_MISMATCH.
        Path fTrunc = Files.write(tmp.resolve("trunc.ndjson"), content);
        try (TransferTestServer server = TransferTestServer.start(req -> {
            try {
                Files.write(fTrunc, "short".getBytes(StandardCharsets.UTF_8));
            } catch (IOException io) {
                throw new UncheckedIOException(io);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
        })) {
            assertThatThrownBy(() -> client().send(fTrunc, staging, server.url()))
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_UPLOAD_MISMATCH));
        }

        // 4. File modified during POST -> post-send PreparedFile.measure mismatch -> TESTS_UPLOAD_MISMATCH.
        Path fMutated = Files.write(tmp.resolve("mutated.ndjson"), content);
        try (TransferTestServer server = TransferTestServer.start(req -> {
            if ("GET".equals(req.method())) {
                return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
            }
            try {
                Files.write(fMutated, "fedcba9876543210".getBytes(StandardCharsets.UTF_8));
            } catch (IOException io) {
                throw new UncheckedIOException(io);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, content.length, 1));
        })) {
            assertThatThrownBy(() -> client().send(fMutated, staging, server.url()))
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_UPLOAD_MISMATCH));
        }
    }
}
