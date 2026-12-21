// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.AttachmentsUploadCommand.StagedFile;
import org.veridger.cli.attachment.AttachmentsUploadCommand.Staging;
import org.veridger.cli.seed.InstallDefaults;
import org.veridger.cli.seed.PackagedSeed;
import org.veridger.cli.support.TransferTestServer;
import org.veridger.cli.support.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/** Boundary, mid-stream failure, acknowledgement, and retry-interrupt tests for {@link UploadClient}. */
class UploadClientBoundaryTest {

    private static final String TICKET = "upload-ticket.signature";

    @TempDir
    Path tmp;

    private UploadClient uploadClient() {
        return new UploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                new TransferHttp(JsonMapper.builder().build()));
    }

    private static String statusJson(String attachmentId, int seq, String fileName, String state, long size,
            String sha256, long received, long sequence) {
        return "{\"attachmentId\":\"" + attachmentId + "\",\"seq\":" + seq + ",\"fileName\":\"" + fileName
                + "\",\"state\":\"" + state + "\",\"size\":" + size + ",\"sha256\":\"" + sha256
                + "\",\"received\":" + received + ",\"sequence\":" + sequence + "}";
    }

    @Test
    @DisplayName("rejects a file whose length matches the server declaration but whose sha256 differs")
    void rejectsSameSizeWithDifferentSha256() throws IOException {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("same-size.txt"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String wrongSha = "a".repeat(64);

        try (TransferTestServer server = TransferTestServer.start(request -> Reply.json(200,
                statusJson(attachmentId, 0, "same-size.txt", "STAGING", content.length, wrongSha, 0, 0)))) {
            assertThatThrownBy(() -> uploadClient().send(file, uploadId, TICKET, server.url()))
                    .isInstanceOfSatisfying(UsageException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_FILE_INVALID);
                        assertThat(failure.arguments()).anyMatch(arg -> arg.contains("does not match declared"));
                    });
            assertThat(server.requests()).noneMatch(req -> "POST".equals(req.method()));
        }
    }

    @Test
    @DisplayName("reports invalid file IO failure when the file vanishes between status check and chunk read")
    void reportsIoFailureWhenFileDisappearsBeforeChunkRead() throws IOException {
        byte[] content = "vanishing-payload".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("vanishing.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return Reply.json(200, statusJson(attachmentId, 0, "vanishing.bin", "STAGING",
                        content.length, sha, 0, 0));
            }
            return Reply.of(500, new byte[0]);
        })) {
            assertThatThrownBy(() -> uploadClient().send(file, uploadId, TICKET, server.url()))
                    .isInstanceOfSatisfying(UsageException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_FILE_INVALID);
                        assertThat(failure.arguments()).containsExactly(file.toString(), "NoSuchFileException");
                        assertThat(failure.getCause()).isInstanceOf(IOException.class);
                    });
        }
    }

    @Test
    @DisplayName("returns stopped with partial resume coordinates when a later chunk fails after earlier chunks succeeded")
    void returnsStoppedWithPartialResumeCoordinates() throws IOException {
        byte[] content = new byte[AttachmentProperties.CHUNK_BYTES + 128];
        new Random(29).nextBytes(content);
        Path file = Files.write(tmp.resolve("multi-chunk.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        AtomicInteger posts = new AtomicInteger();
        AtomicInteger gets = new AtomicInteger();

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                if (gets.incrementAndGet() == 1) {
                    return Reply.json(200, statusJson(attachmentId, 0, "multi-chunk.bin", "STAGING",
                            content.length, sha, 0, 0));
                }
                return Reply.json(200, statusJson(attachmentId, 0, "multi-chunk.bin", "STAGING",
                        content.length, sha, AttachmentProperties.CHUNK_BYTES, 1));
            }
            if (posts.incrementAndGet() == 1) {
                return Reply.json(200, "{\"sequence\":0,\"received\":" + AttachmentProperties.CHUNK_BYTES + "}");
            }
            // the answer of the second chunk breaks off (a 5xx would be sent again, see TestUploadClientBoundaryTest)
            return Reply.truncated("{\"sequence\":1".getBytes(StandardCharsets.UTF_8));
        })) {
            UploadClient.Outcome outcome = uploadClient().send(file, uploadId, TICKET, server.url());

            assertThat(outcome).isEqualTo(new UploadClient.Stopped("ATTACHMENTS_TRANSFER_FAILED",
                    AttachmentProperties.CHUNK_BYTES, 1L));
            assertThat(posts).hasValue(2);
            assertThat(gets).hasValue(2);
        }
    }

    @Test
    @DisplayName("does not retry forbidden chunk refusals and rejects acknowledgements with mismatched received byte count")
    void non409RefusalNotRetriedAndMismatchedReceivedAckStopsUpload() throws IOException {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("chunk.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                return Reply.json(200, statusJson(attachmentId, 0, "chunk.bin", "STAGING",
                        content.length, sha, 0, 0));
            }
            return Reply.json(403, "{\"code\":\"TICKET_EXPIRED\"}");
        })) {
            assertThatThrownBy(() -> uploadClient().send(file, uploadId, TICKET, server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
                        assertThat(failure.arguments()).contains("403", "TICKET_EXPIRED");
                    });
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method()))).hasSize(1);
        }

        // Sequence matches (0) but received byte count does not match expected length
        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                return Reply.json(200, statusJson(attachmentId, 0, "chunk.bin", "STAGING",
                        content.length, sha, 0, 0));
            }
            return Reply.json(200, "{\"sequence\":0,\"received\":999}");
        })) {
            UploadClient.Outcome outcome = uploadClient().send(file, uploadId, TICKET, server.url());

            assertThat(outcome).isEqualTo(new UploadClient.Stopped("ATTACHMENTS_TRANSFER_FAILED", 0L, 0L));
        }
    }

    @Test
    @DisplayName("when the status cannot be read after a chunk fails, the stop names the position the server last acknowledged, not the start of the file")
    void aFailedStatusProbeKeepsTheAcknowledgedPosition() throws IOException {
        byte[] content = new byte[AttachmentProperties.CHUNK_BYTES + 128];
        new Random(31).nextBytes(content);
        Path file = Files.write(tmp.resolve("probe-fails.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        AtomicInteger posts = new AtomicInteger();
        AtomicInteger gets = new AtomicInteger();

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                if (gets.incrementAndGet() == 1) {
                    return Reply.json(200, statusJson(attachmentId, 0, "probe-fails.bin", "STAGING",
                            content.length, sha, 0, 0));
                }
                // the question after the failure is refused too
                return Reply.json(403, "{\"code\":\"TICKET_EXPIRED\"}");
            }
            if (posts.incrementAndGet() == 1) {
                return Reply.json(200, "{\"sequence\":0,\"received\":" + AttachmentProperties.CHUNK_BYTES + "}");
            }
            return Reply.truncated("{\"sequence\":1".getBytes(StandardCharsets.UTF_8));
        })) {
            UploadClient.Outcome outcome = uploadClient().send(file, uploadId, TICKET, server.url());

            assertThat(outcome).isEqualTo(new UploadClient.Stopped("ATTACHMENTS_TRANSFER_FAILED",
                    AttachmentProperties.CHUNK_BYTES, 1L));
            assertThat(posts).hasValue(2);
            assertThat(gets).hasValue(2);
        }
    }

    @Test
    @DisplayName("reports failed transfer when status response stream is truncated before completion")
    void truncatedStatusBodyFailsTransfer() throws IOException {
        Path file = Files.writeString(tmp.resolve("truncated.bin"), "abc", StandardCharsets.UTF_8);
        String uploadId = UUID.randomUUID().toString();

        try (TransferTestServer server = TransferTestServer.start(
                request -> Reply.truncated("{\"state\":\"STAGING\"".getBytes(StandardCharsets.UTF_8)))) {
            assertThatThrownBy(() -> uploadClient().send(file, uploadId, TICKET, server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(failure.getCause()).isNotNull();
                    });
        }
    }

    @Test
    @DisplayName("WCL-06 interrupting a thread during busy backoff restores interrupt status and fails transfer: the thread is interrupted while it is in the wait of 1 s for the busy server, not after a time of the test")
    void interruptDuringBusyBackoffRestoresInterruptFlag() throws Exception {
        byte[] content = "busy-payload".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("busy.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        CountDownLatch waiting = new CountDownLatch(1);
        List<Duration> waits = new CopyOnWriteArrayList<>();
        // the wait of the client: it says that it waits, then waits until the thread is interrupted
        TransferHttp.Pause untilInterrupted = wait -> {
            waits.add(wait);
            waiting.countDown();
            new CountDownLatch(1).await();
        };

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                return Reply.json(200, statusJson(attachmentId, 0, "busy.bin", "STAGING",
                        content.length, sha, 0, 0));
            }
            return Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}");
        })) {
            Staging staging = new Staging(attachmentId, List.of(new StagedFile(0, uploadId, TICKET)), null);
            AtomicReference<FailureException> caught = new AtomicReference<>();
            AtomicReference<Boolean> interrupted = new AtomicReference<>();
            UploadClient client = new UploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                    new TransferHttp(JsonMapper.builder().build(), untilInterrupted));

            Thread worker = new Thread(() -> {
                try {
                    client.sendBundle(List.of(file), staging, server.url());
                } catch (FailureException failure) {
                    caught.set(failure);
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            worker.start();
            // bounds that only keep a broken client from hanging the build; the order of the events decides the case
            assertThat(waiting.await(60, TimeUnit.SECONDS)).as("the client waits for the busy server").isTrue();
            worker.interrupt();
            worker.join(60_000);

            assertThat(waits).as("the first wait for a busy server").containsExactly(Duration.ofSeconds(1));
            assertThat(worker.isAlive()).isFalse();
            assertThat(caught.get()).isNotNull();
            assertThat(caught.get().code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
            assertThat(caught.get().arguments()).contains("interrupted");
            assertThat(caught.get().getCause()).isInstanceOf(InterruptedException.class);
            assertThat(interrupted.get()).isTrue();
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method()))).hasSize(1);
        }
    }

    @Test
    @DisplayName("exhausting busy retries preserves the 409 FailureException cause on ATTACHMENTS_TRANSFER_BUSY")
    void exhaustingBusyRetriesPreservesRefusalCause() throws Exception {
        byte[] content = "busy-retries".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("busy-exhausted.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                return Reply.json(200, statusJson(attachmentId, 0, "busy-exhausted.bin", "STAGING",
                        content.length, sha, 0, 0));
            }
            return Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}");
        })) {
            Staging staging = new Staging(attachmentId, List.of(new StagedFile(0, uploadId, TICKET)), null);
            UploadClient client = new UploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                    new TransferHttp(JsonMapper.builder().build(), wait -> { }));
            assertThatThrownBy(() -> client.sendBundle(List.of(file), staging, server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_BUSY);
                        assertThat(failure.getCause()).isInstanceOfSatisfying(FailureException.class,
                                cause -> assertThat(cause.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED));
                    });
        }
    }
}
