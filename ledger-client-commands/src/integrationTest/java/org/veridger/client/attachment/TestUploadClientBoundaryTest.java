// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("INT")
class TestUploadClientBoundaryTest {

    private static final String TICKET = "secret-upload-ticket.signature";

    @TempDir
    Path tmp;

    private TestUploadClient client() {
        return new TestUploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                new TransferHttp(JsonMapper.builder().build()));
    }

    private static TestUploadClient recordingClient(List<Duration> waits) {
        return new TestUploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                new TransferHttp(JsonMapper.builder().build(), waits::add));
    }

    private static TestUploadClient.Staging stagingFor(String id, byte[] content, String sha) {
        return new TestUploadClient.Staging(id, content.length, sha, TICKET, null);
    }

    private static String progressJson(String id, String state, long size, String sha, long received, int seq) {
        return "{\"ingestId\":\"" + id + "\",\"state\":\"" + state + "\",\"size\":" + size
                + ",\"sha256\":\"" + sha + "\",\"received\":" + received + ",\"sequence\":" + seq + "}";
    }

    /** A file of results on this machine and the place that the server has staged for it. */
    private record StagedResults(Path file, TestUploadClient.Staging staging) {

        /** The answer of the server that has none of the file yet. */
        Reply staged() {
            return Reply.json(200, progressJson(staging.ingestId(), "STAGED", staging.size(), staging.sha256(), 0, 0));
        }

        /** The answer of the server that has read the whole file. */
        Reply parsed() {
            return Reply.json(200, progressJson(staging.ingestId(), "PARSED", staging.size(), staging.sha256(), staging.size(), 1));
        }
    }

    private StagedResults stagedResults(String fileName, String text) throws IOException {
        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        return new StagedResults(Files.write(tmp.resolve(fileName), content),
                stagingFor(UUID.randomUUID().toString(), content, Sha256.ofBytes(content).hex()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9113")
    @Test
    void stagingToStringOmitsTicketAndNonStagedSendShortCircuits() throws Exception {
        byte[] content = "result-bytes".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("results.ndjson"), content);
        String id = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        TestUploadClient.Staging staging = new TestUploadClient.Staging(id, content.length, sha, TICKET, null);

        assertThat(staging.toString()).contains(id).doesNotContain(TICKET);

        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200,
                progressJson(id, "PARSED", content.length, sha, content.length, 1)))) {
            TestUploadClient.Progress progress = client().send(file, staging, server.url());
            assertThat(progress.state()).isEqualTo("PARSED");
            assertThat(server.requests()).noneMatch(req -> "POST".equals(req.method()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9114")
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
            try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, body))) {
                assertThatThrownBy(() -> client().progress(staging, server.url()))
                        .isInstanceOfSatisfying(FailureException.class,
                                e -> assertThat(e.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED));
            }
        }

        // Oversized answer (over the one limit of every transfer path).
        byte[] oversized = new byte[TransferHttp.MAX_ANSWER_BYTES + 1];
        java.util.Arrays.fill(oversized, (byte) ' ');
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(200, oversized))) {
            assertThatThrownBy(() -> client().progress(staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class,
                            e -> assertThat(e.arguments()).contains("AnswerTooLarge"));
        }

        // JSON null -> EmptyAnswer.
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, "null"))) {
            assertThatThrownBy(() -> client().progress(staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class,
                            e -> assertThat(e.arguments()).contains("EmptyAnswer"));
        }

        // Malformed JSON -> JacksonException wrapped in FailureException with original cause preserved.
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, "{broken"))) {
            assertThatThrownBy(() -> client().progress(staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(e.getCause()).isInstanceOf(JacksonException.class);
                    });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9115")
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
        try (TransferTestServer server = TransferTestServer.start(_ -> {
            try {
                Files.deleteIfExists(fVanish);
            } catch (IOException io) {
                throw new UncheckedIOException(io);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
        })) {
            assertThatThrownBy(() -> client().send(fVanish, staging, server.url()))
                    .isInstanceOfSatisfying(UsageException.class, e -> {
                        assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_UPLOAD_MISMATCH);
                        assertThat(e.getCause()).isInstanceOf(IOException.class);
                    });
        }

        // 3. File truncated before chunk read -> readAt hits EOF -> TESTS_UPLOAD_MISMATCH.
        Path fTrunc = Files.write(tmp.resolve("trunc.ndjson"), content);
        try (TransferTestServer server = TransferTestServer.start(_ -> {
            try {
                Files.writeString(fTrunc, "short", StandardCharsets.UTF_8);
            } catch (IOException io) {
                throw new UncheckedIOException(io);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
        })) {
            assertThatThrownBy(() -> client().send(fTrunc, staging, server.url()))
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_UPLOAD_MISMATCH));
        }

        // 4. File modified during POST -> post-send PreparedFile.measure mismatch -> TESTS_UPLOAD_MISMATCH.
        Path fMutated = Files.write(tmp.resolve("mutated.ndjson"), content);
        try (TransferTestServer server = TransferTestServer.start(req -> {
            if ("GET".equals(req.method())) {
                return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
            }
            try {
                Files.writeString(fMutated, "fedcba9876543210", StandardCharsets.UTF_8);
            } catch (IOException io) {
                throw new UncheckedIOException(io);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, content.length, 1));
        })) {
            assertThatThrownBy(() -> client().send(fMutated, staging, server.url()))
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_UPLOAD_MISMATCH));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9697")
    @Test
    @DisplayName("a chunk of test results that the server answers with 409 ARTIFACT_BUSY is sent again after the wait of the attachment chunks, and the upload then succeeds")
    void aBusyChunkIsSentAgainAndTheUploadSucceeds() throws Exception {
        StagedResults results = stagedResults("busy.ndjson", "busy-results");
        AtomicInteger posts = new AtomicInteger();
        List<Duration> waits = new CopyOnWriteArrayList<>();
        TestUploadClient client = recordingClient(waits);

        try (TransferTestServer server = TransferTestServer.start(req -> {
            if ("GET".equals(req.method())) {
                return results.staged();
            }
            return posts.incrementAndGet() == 1 ? Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}")
                    : results.parsed();
        })) {
            TestUploadClient.Progress progress = client.send(results.file(), results.staging(), server.url());

            assertThat(progress.state()).isEqualTo("PARSED");
            assertThat(progress.received()).isEqualTo(results.staging().size());
            assertThat(waits).containsExactly(Duration.ofSeconds(1));
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method())))
                    .extracting(req -> req.requiredField("sequence")).containsExactly("0", "0");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9698")
    @Test
    @DisplayName("a chunk of test results that stays busy ends as ATTACHMENTS_TRANSFER_BUSY after the same four tries as an attachment chunk")
    void aChunkThatStaysBusyEndsAsTransferBusy() throws Exception {
        StagedResults results = stagedResults("still-busy.ndjson", "still-busy");
        List<Duration> waits = new CopyOnWriteArrayList<>();
        TestUploadClient client = recordingClient(waits);

        try (TransferTestServer server = TransferTestServer.start(req -> "GET".equals(req.method())
                ? results.staged()
                : Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}"))) {
            assertThatThrownBy(() -> client.send(results.file(), results.staging(), server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_BUSY);
                        assertThat(failure.arguments()).hasSize(2).last().isEqualTo("4");
                    });
            assertThat(waits).containsExactlyElementsOf(TransferHttp.BUSY_WAITS);
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method()))).hasSize(4);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9699")
    @Test
    @DisplayName("a chunk that the server answers with 503 is sent again after the wait of a busy chunk, and the upload then succeeds")
    void aChunkAnsweredWithAServerFailureIsSentAgain() throws Exception {
        StagedResults results = stagedResults("unavailable-once.ndjson", "unavailable-once");
        AtomicInteger posts = new AtomicInteger();
        List<Duration> waits = new CopyOnWriteArrayList<>();
        TestUploadClient client = recordingClient(waits);

        try (TransferTestServer server = TransferTestServer.start(req -> {
            if ("GET".equals(req.method())) {
                return results.staged();
            }
            return posts.incrementAndGet() == 1 ? Reply.json(503, "{\"code\":\"INTERNAL_ERROR\"}")
                    : results.parsed();
        })) {
            TestUploadClient.Progress progress = client.send(results.file(), results.staging(), server.url());

            assertThat(progress.state()).isEqualTo("PARSED");
            assertThat(waits).containsExactly(Duration.ofSeconds(1));
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method())))
                    .extracting(req -> req.requiredField("sequence")).containsExactly("0", "0");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9700")
    @Test
    @DisplayName("a chunk that the server keeps answering with 503 ends as ATTACHMENTS_TRANSFER_FAILED naming the status after the four tries of a busy chunk; a 4xx is not sent again")
    void aLastingServerFailureEndsAfterTheBusyTries() throws Exception {
        StagedResults results = stagedResults("unavailable.ndjson", "unavailable");
        List<Duration> waits = new CopyOnWriteArrayList<>();
        TestUploadClient client = recordingClient(waits);

        try (TransferTestServer server = TransferTestServer.start(req -> "GET".equals(req.method())
                ? results.staged()
                : Reply.json(503, "{\"code\":\"INTERNAL_ERROR\"}"))) {
            assertThatThrownBy(() -> client.send(results.file(), results.staging(), server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(failure.arguments()).last().isEqualTo("HTTP 503");
                    });
            assertThat(waits).containsExactlyElementsOf(TransferHttp.BUSY_WAITS);
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method()))).hasSize(4);
        }

        List<Duration> noWaits = new CopyOnWriteArrayList<>();
        TestUploadClient refusedClient = new TestUploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                new TransferHttp(JsonMapper.builder().build(), noWaits::add));
        try (TransferTestServer server = TransferTestServer.start(req -> "GET".equals(req.method())
                ? results.staged()
                : Reply.json(400, "{\"code\":\"VALIDATION_FAILED\"}"))) {
            assertThatThrownBy(() -> refusedClient.send(results.file(), results.staging(), server.url()))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED));
            assertThat(noWaits).isEmpty();
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method()))).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9701")
    @Test
    @DisplayName("another file with the same bytes that takes the place of the measured one during the first call is refused before a byte is sent")
    void refusesAFileReplacedDuringTheRoundTrip() throws Exception {
        byte[] content = "same-bytes".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("replaced.ndjson"), content);
        String id = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                ReplacedFile.replaceWithCopy(file, content);
            }
            return Reply.json(200, progressJson(id, "STAGED", content.length, sha, 0, 0));
        })) {
            assertThatThrownBy(() -> client().send(file, stagingFor(id, content, sha), server.url()))
                    .isInstanceOfSatisfying(UsageException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_UPLOAD_MISMATCH);
                        assertThat(refused.getCause()).hasMessageContaining("changed since it was checked");
                    });
            assertThat(server.requests()).noneMatch(request -> "POST".equals(request.method()));
        }
    }
}
