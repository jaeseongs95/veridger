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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.core.retry.RetryException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientCommands;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.HttpConnections;
import org.veridger.client.attachment.Staging.StagedFile;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.domain.rule.TransferLimits;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/** Boundary, mid-stream failure, acknowledgement, and retry-interrupt tests for {@link UploadClient}. */
@VeridgerKind("INT")
class UploadClientBoundaryTest {

    private static final String TICKET = "upload-ticket.signature";
    private static final CliMessages KOREAN = CliMessages.of(ClientCommands.BASENAMES).in(Locale.KOREAN);

    @TempDir
    Path tmp;

    private UploadClient uploadClient() {
        return new UploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                new TransferHttp(JsonMapper.builder().build(), HttpConnections.clientOfThisProcess(), TransferHttp.busyWaits()));
    }

    private static CommandCall call(RecordingOutput output) {
        return Calls.writing(output, KOREAN);
    }

    private static String statusJson(String attachmentId, String fileName, long size,
            String sha256, long received, long sequence) {
        return statusJson(attachmentId, 0, fileName, size, sha256, received, sequence);
    }

    private static String statusJson(String attachmentId, int seq, String fileName, long size,
            String sha256, long received, long sequence) {
        return "{\"attachmentId\":\"" + attachmentId + "\",\"seq\":" + seq + ",\"fileName\":\"" + fileName
                + "\",\"state\":\"STAGING\",\"size\":" + size + ",\"sha256\":\"" + sha256
                + "\",\"received\":" + received + ",\"sequence\":" + sequence + "}";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9117")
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
                return Reply.json(200, statusJson(attachmentId, "vanishing.bin",
                        content.length, sha, 0, 0));
            }
            return Reply.of(500, new byte[0]);
        })) {
            assertThatThrownBy(() -> uploadClient().send(call(new RecordingOutput()), file, uploadId, TICKET, server.url()))
                    .isInstanceOfSatisfying(UsageException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                        assertThat(failure.arguments()).containsExactly(file.toString(), "NoSuchFileException");
                        assertThat(failure.getCause()).isInstanceOf(IOException.class);
                    });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9118")
    @Test
    @DisplayName("returns stopped with partial resume coordinates when a later chunk fails after earlier chunks succeeded")
    void returnsStoppedWithPartialResumeCoordinates() throws IOException {
        byte[] content = new byte[TransferLimits.CHUNK_BYTES + 128];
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
                    return Reply.json(200, statusJson(attachmentId, "multi-chunk.bin",
                            content.length, sha, 0, 0));
                }
                return Reply.json(200, statusJson(attachmentId, "multi-chunk.bin",
                        content.length, sha, TransferLimits.CHUNK_BYTES, 1));
            }
            if (posts.incrementAndGet() == 1) {
                return Reply.json(200, "{\"sequence\":0,\"received\":" + TransferLimits.CHUNK_BYTES + "}");
            }
            // the answer of the second chunk breaks off (a 5xx would be sent again, see TestUploadClientBoundaryTest)
            return Reply.truncated("{\"sequence\":1".getBytes(StandardCharsets.UTF_8));
        })) {
            UploadClient.Outcome outcome = uploadClient().send(call(new RecordingOutput()), file, uploadId, TICKET, server.url());

            assertThat(outcome).isEqualTo(new UploadClient.Stopped("ATTACHMENTS_TRANSFER_FAILED",
                    TransferLimits.CHUNK_BYTES, 1L));
            assertThat(posts).hasValue(2);
            assertThat(gets).hasValue(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9119")
    @Test
    @DisplayName("an acknowledgement of another number of bytes than was sent stops the upload")
    void anAcknowledgementOfAnotherLengthStopsTheUpload() throws IOException {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("chunk.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();

        // Sequence matches (0) but received byte count does not match expected length
        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                return Reply.json(200, statusJson(attachmentId, "chunk.bin",
                        content.length, sha, 0, 0));
            }
            return Reply.json(200, "{\"sequence\":0,\"received\":999}");
        })) {
            UploadClient.Outcome outcome = uploadClient().send(call(new RecordingOutput()), file, uploadId, TICKET, server.url());

            assertThat(outcome).isEqualTo(new UploadClient.Stopped("ATTACHMENTS_TRANSFER_FAILED", 0L, 0L));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9709")
    @Test
    @DisplayName("when the status cannot be read after a chunk fails, or names a place that the file does not have, the stop names the position the server last acknowledged, not the start of the file, and the caller is told in the language of the call")
    void aFailedStatusProbeKeepsTheAcknowledgedPosition() throws IOException {
        byte[] content = new byte[TransferLimits.CHUNK_BYTES + 128];
        new Random(31).nextBytes(content);
        Path file = Files.write(tmp.resolve("probe-fails.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        // the question after the failure is refused too, or its answer cannot be
        List<Reply> probes = List.of(Reply.json(403, "{\"code\":\"TICKET_EXPIRED\"}"),
                Reply.json(200, statusJson(attachmentId, "probe-fails.bin", content.length, sha, -1, 1)),
                Reply.json(200, statusJson(attachmentId, "probe-fails.bin", content.length, sha, content.length + 1L, 1)),
                Reply.json(200, statusJson(attachmentId, "probe-fails.bin", content.length, sha, 0, -1)));

        for (Reply probe : probes) {
            AtomicInteger posts = new AtomicInteger();
            AtomicInteger gets = new AtomicInteger();
            try (TransferTestServer server = TransferTestServer.start(request -> {
                if ("GET".equals(request.method())) {
                    return gets.incrementAndGet() > 1 ? probe
                            : Reply.json(200, statusJson(attachmentId, "probe-fails.bin", content.length, sha, 0, 0));
                }
                if (posts.incrementAndGet() == 1) {
                    return Reply.json(200, "{\"sequence\":0,\"received\":" + TransferLimits.CHUNK_BYTES + "}");
                }
                return Reply.truncated("{\"sequence\":1".getBytes(StandardCharsets.UTF_8));
            })) {
                RecordingOutput output = new RecordingOutput();
                UploadClient.Outcome outcome = uploadClient().send(call(output), file, uploadId, TICKET, server.url());

                assertThat(outcome).isEqualTo(new UploadClient.Stopped("ATTACHMENTS_TRANSFER_FAILED",
                        TransferLimits.CHUNK_BYTES, 1L));
                assertThat(posts).hasValue(2);
                assertThat(gets).hasValue(2);
                assertThat(output.warnings()).as("the caller is told")
                        .containsExactly(KOREAN.get("attachments-send.warn.status-unread", uploadId));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9121")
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
        // the wait of the client says that it begins and lasts until the thread is interrupted
        BackOff product = RecordingBackOff.of(waits, Duration.ofDays(1).toMillis());
        BackOff untilInterrupted = () -> {
            BackOffExecution execution = product.start();
            return () -> {
                long wait = execution.nextBackOff();
                waiting.countDown();
                return wait;
            };
        };

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if ("GET".equals(request.method())) {
                return Reply.json(200, statusJson(attachmentId, "busy.bin",
                        content.length, sha, 0, 0));
            }
            return Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}");
        })) {
            Staging staging = new Staging(attachmentId, List.of(new StagedFile(0, uploadId, TICKET)), null);
            AtomicReference<@Nullable FailureException> caught = new AtomicReference<>();
            AtomicReference<@Nullable Boolean> interrupted = new AtomicReference<>();
            UploadClient client = new UploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                    new TransferHttp(JsonMapper.builder().build(), HttpConnections.clientOfThisProcess(), untilInterrupted));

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
            FailureException failure = Objects.requireNonNull(caught.get());
            assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
            assertThat(failure.arguments()).contains("interrupted");
            assertThat(failure.getCause()).isInstanceOf(RetryException.class);
            assertThat(interrupted.get()).isTrue();
            assertThat(server.requests().stream().filter(req -> "POST".equals(req.method()))).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9710")
    @Test
    @DisplayName("a file that is replaced after it was measured is refused although its bytes are the same, and no byte is sent")
    void refusesAFileReplacedDuringTheRoundTrip() throws Exception {
        byte[] content = "replaced-on-the-way".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("replaced.bin"), content);
        Path second = Files.write(tmp.resolve("second.bin"), content);
        String attachmentId = UUID.randomUUID().toString();
        String firstUpload = UUID.randomUUID().toString();
        String secondUpload = UUID.randomUUID().toString();
        String sha = Sha256.ofBytes(content).hex();
        AtomicReference<String> replacedAt = new AtomicReference<>(firstUpload);

        try (TransferTestServer server = TransferTestServer.start(request -> {
            if (!"GET".equals(request.method())) {
                return Reply.json(500, "{}");
            }
            boolean ofSecond = request.query().contains(secondUpload);
            if (request.query().contains(replacedAt.get())) {
                ReplacedFile.replaceWithCopy(file, content);
            }
            return Reply.json(200, statusJson(attachmentId, ofSecond ? 1 : 0, ofSecond ? "second.bin" : "replaced.bin",
                    content.length, sha, 0, 0));
        })) {
            UploadClient client = new UploadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                    new TransferHttp(JsonMapper.builder().build(), HttpConnections.clientOfThisProcess(),
                            RecordingBackOff.of(new ArrayList<>(), 0)));
            assertRefusedAsChanged(() -> client.send(call(new RecordingOutput()), file, firstUpload, TICKET, server.url()));

            // the first file of a bundle is measured, and is replaced while the server is asked for the second one
            replacedAt.set(secondUpload);
            Files.write(file, content);
            Staging staging = new Staging(attachmentId, List.of(new StagedFile(0, firstUpload, TICKET),
                    new StagedFile(1, secondUpload, TICKET)), null);
            assertRefusedAsChanged(() -> client.sendBundle(List.of(file, second), staging, server.url()));
            assertThat(server.requests()).isNotEmpty().noneMatch(request -> "POST".equals(request.method()));
        }
    }

    private static void assertRefusedAsChanged(ThrowingCallable sending) {
        assertThatThrownBy(sending).isInstanceOfSatisfying(UsageException.class, refused -> {
            assertThat(refused.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(refused.getCause()).hasMessageContaining("changed since it was checked");
        });
    }

}
