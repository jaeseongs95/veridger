// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.AttachmentsUploadCommand.BundleSent;
import org.veridger.cli.attachment.AttachmentsUploadCommand.FileSent;
import org.veridger.cli.attachment.AttachmentsUploadCommand.StagedFile;
import org.veridger.cli.attachment.AttachmentsUploadCommand.Staging;
import org.veridger.domain.value.Sha256;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Resumable file uploader for {@code ledger-cli attachments-send} and {@code attachments-upload send}. The signed upload
 * ticket that {@code artifact_begin} issued for a file is the only credential: where the server stands is read with
 * {@code GET /attachments/upload-chunk} and every chunk is sent with {@code POST /attachments/upload-chunk}, with no MCP
 * connection, no bearer token and no browser sign-in, so the bytes of a large file never pass through the context of a model.
 */
@Component
public class UploadClient {

    private static final Logger LOG = LoggerFactory.getLogger(UploadClient.class);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(120);
    private static final List<Duration> BUSY_WAITS = List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
    /** An answer of this server is a few hundred bytes; anything much larger is not one. */
    private static final int MAX_ANSWER_BYTES = 65_536;

    /** Outcome of a send attempt: either complete or stopped with server resume coordinates. */
    public sealed interface Outcome {
    }

    /** Every byte of {@code file} is now staged on the server under {@code uploadId}. */
    public record Sent(String uploadId, String attachmentId, int seq, long received) implements Outcome {
    }

    /** Sending paused mid-stream; re-running {@code attachments-send} resumes cleanly from {@code received}. */
    public record Stopped(String message, long received, long nextSequence) implements Outcome {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UploadStatusPayload(String attachmentId, Integer seq, String state, Long size, String sha256,
            Long received, Long sequence, String fileName) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ChunkAckPayload(Long sequence, Long received) {
    }

    /** The wait before a chunk is sent again to a busy server; a seam for the tests of the wait. */
    @FunctionalInterface
    interface Pause {
        void sleep(Duration wait) throws InterruptedException;
    }

    private final TransferEndpoint endpoint;
    private final JsonMapper json;
    private final Pause pause;

    @Autowired
    UploadClient(TransferEndpoint endpoint, JsonMapper json) {
        this(endpoint, json, Thread::sleep);
    }

    UploadClient(TransferEndpoint endpoint, JsonMapper json, Pause pause) {
        this.endpoint = endpoint;
        this.json = json;
        this.pause = pause;
    }

    /** Sends {@code file} to the staged {@code uploadId} at {@code urlOption} (or the default local server). */
    public Outcome send(Path file, String uploadId, String ticket, String urlOption) {
        PreparedFile.Measure local = PreparedFile.measure(file);
        URI base = endpoint.resolve(urlOption);
        try (HttpClient client = TransferHttp.client()) {
            UploadStatusPayload status = readStatus(client, base, uploadId, ticket);
            String attachmentId = status.attachmentId();
            int seq = status.seq() == null ? 0 : status.seq();
            if ("COMPLETED".equals(status.state())) {
                long received = status.received() == null ? 0L : status.received();
                return new Sent(uploadId, attachmentId, seq, received);
            }
            if (status.size() == null || status.size() != local.size()
                    || !Objects.equals(status.sha256(), local.sha256())) {
                throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, String.valueOf(file),
                        "does not match declared size/sha256 on server; prepare and begin a new upload");
            }
            long offset = status.received() == null ? 0L : status.received();
            long sequence = status.sequence() == null ? 0L : status.sequence();
            return sendAndVerify(client, base, ticket, file, uploadId, attachmentId, seq, local, offset, sequence);
        }
    }

    /** Checks the staged manifest before sending any data and resumes files at their server offsets. */
    BundleSent sendBundle(List<Path> paths, Staging staging, String urlOption) {
        URI base = endpoint.resolve(urlOption, staging.transferUrl());
        List<PendingFile> pending = new ArrayList<>(paths.size());
        try (HttpClient client = TransferHttp.client()) {
            for (int index = 0; index < paths.size(); index++) {
                Path file = paths.get(index);
                StagedFile entry = staging.files().get(index);
                UploadStatusPayload status = readStatus(client, base, entry.uploadId(), entry.uploadTicket());
                PreparedFile.Measure local = PreparedFile.measure(file);
                pending.add(checkStagedFile(staging, index, file, entry, status, local));
            }
            List<FileSent> sent = new ArrayList<>(pending.size());
            for (PendingFile item : pending) {
                sendChunks(item.path(), item.result().size(), item.received(), item.sequence(),
                        (sequence, received, data) -> sendChunk(client, base, item.ticket(), item.uploadId(),
                                sequence, data, received));
                requireUnchanged(item.path(), new PreparedFile.Measure(item.result().size(), item.result().sha256()));
                sent.add(item.result());
            }
            return new BundleSent(staging.attachmentId(), List.copyOf(sent));
        }
    }

    private static PendingFile checkStagedFile(Staging staging, int index, Path file, StagedFile entry,
            UploadStatusPayload status, PreparedFile.Measure local) {
        String fileName = file.getFileName().toString();
        if (!Objects.equals(staging.attachmentId(), status.attachmentId())
                || !Objects.equals(index, status.seq()) || !Objects.equals(fileName, status.fileName())
                || !Objects.equals(local.size(), status.size()) || !Objects.equals(local.sha256(), status.sha256())) {
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, file.toString(),
                    "does not match the staged attachment, name, size or SHA-256");
        }
        if (status.received() == null || status.received() < 0 || status.received() > local.size()
                || status.sequence() == null || status.sequence() < 0) {
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, file.toString(),
                    "server returned an invalid upload position");
        }
        return new PendingFile(file, entry.uploadId(), entry.uploadTicket(), status.received(), status.sequence(),
                new FileSent(index, fileName, local.size(), local.sha256()));
    }

    private record PendingFile(Path path, String uploadId, String ticket, long received, long sequence,
            FileSent result) {
    }

    private Outcome sendAndVerify(HttpClient client, URI base, String ticket, Path file, String uploadId,
            String attachmentId, int seq, PreparedFile.Measure local, long offset, long sequence) {
        try {
            sendChunks(file, local.size(), offset, sequence,
                    (seqNo, received, data) -> sendChunk(client, base, ticket, uploadId, seqNo, data, received));
            requireUnchanged(file, local);
            return new Sent(uploadId, attachmentId, seq, local.size());
        } catch (FailureException interrupted) {
            if (interrupted.code() == ErrorCode.ATTACHMENTS_TRANSFER_REFUSED) {
                throw interrupted;
            }
            LOG.debug("Chunk upload interrupted for {}; probing server status.", uploadId, interrupted);
            return stopped(client, base, ticket, uploadId, local.size(), interrupted.code().name());
        }
    }

    private static void requireUnchanged(Path file, PreparedFile.Measure local) {
        if (!Objects.equals(local, PreparedFile.measure(file))) {
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, file.toString(), "changed while being sent");
        }
    }

    @FunctionalInterface
    private interface ChunkSender {
        void send(long sequence, long received, byte[] data);
    }

    private static void sendChunks(Path file, long size, long startOffset, long firstSequence,
            ChunkSender sender) {
        long offset = startOffset;
        long sequence = firstSequence;
        boolean more = offset < size;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            while (more) {
                int length = (int) Math.min(AttachmentProperties.CHUNK_BYTES, size - offset);
                byte[] data = readAt(file, channel, offset, length);
                sender.send(sequence, offset + data.length, data);
                offset += data.length;
                sequence++;
                more = offset < size;
            }
        } catch (IOException cause) {
            LOG.debug("The file {} could not be read while sending chunks.", file, cause);
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, cause, String.valueOf(file),
                    cause.getClass().getSimpleName());
        }
    }

    private static byte[] readAt(Path file, FileChannel channel, long offset, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, offset + buffer.position());
            if (read < 0) {
                throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, String.valueOf(file),
                        "shorter than declared during upload");
            }
        }
        return buffer.array();
    }

    private Outcome stopped(HttpClient client, URI base, String ticket, String uploadId, long size, String causeCode) {
        try {
            UploadStatusPayload status = readStatus(client, base, uploadId, ticket);
            long received = status.received() == null ? 0L : status.received();
            long nextSeq = status.sequence() == null ? 0L : status.sequence();
            int seq = status.seq() == null ? 0 : status.seq();
            if ("COMPLETED".equals(status.state()) || (nextSeq > 0L && received == size)) {
                return new Sent(uploadId, status.attachmentId(), seq, received);
            }
            return new Stopped(causeCode, received, nextSeq);
        } catch (FailureException probeFailed) {
            LOG.debug("Status probe after upload interruption also failed for {}.", uploadId, probeFailed);
            return new Stopped(causeCode, 0L, 0L);
        }
    }

    private UploadStatusPayload readStatus(HttpClient client, URI base, String uploadId, String ticket) {
        URI uri = TransferHttp.at(base, TransferHttp.UPLOAD_PATH + "?uploadId="
                + URLEncoder.encode(uploadId, StandardCharsets.UTF_8));
        HttpRequest request = TransferHttp.request(uri).timeout(CALL_TIMEOUT)
                .header(TransferHttp.UPLOAD_HEADER, ticket).GET().build();
        return read(base, TransferHttp.send(client, request, base).body(), UploadStatusPayload.class);
    }

    /**
     * Sends one chunk. A server that answers 409 {@code ARTIFACT_BUSY} (the same file is being appended to) is asked again after
     * a short wait, three times (1, 2 and 4 seconds); if it is still busy the transfer stops with a failure that says that the
     * same command resumes it.
     */
    private void sendChunk(HttpClient client, URI base, String ticket, String uploadId, long sequence, byte[] data,
            long expectedReceived) {
        for (int retry = 0;; retry++) {
            try {
                sendChunkOnce(client, base, ticket, uploadId, sequence, data, expectedReceived);
                return;
            } catch (FailureException refused) {
                if (!isBusy(refused)) {
                    throw refused;
                }
                if (retry == BUSY_WAITS.size()) {
                    throw new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_BUSY, refused, base.toString(),
                            Integer.toString(retry + 1));
                }
                pause(BUSY_WAITS.get(retry), base);
            }
        }
    }

    private static boolean isBusy(FailureException refused) {
        List<String> arguments = refused.arguments();
        return refused.code() == ErrorCode.ATTACHMENTS_TRANSFER_REFUSED && arguments.size() > 2
                && "409".equals(arguments.get(1)) && "ARTIFACT_BUSY".equals(arguments.get(2));
    }

    private void pause(Duration wait, URI base) {
        try {
            pause.sleep(wait);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw TransferHttp.failed(base, "interrupted", interrupted);
        }
    }

    private void sendChunkOnce(HttpClient client, URI base, String ticket, String uploadId, long sequence, byte[] data,
            long expectedReceived) {
        String boundary = UUID.randomUUID().toString();
        ByteArrayOutputStream form = new ByteArrayOutputStream(data.length + 512);
        field(form, boundary, "uploadId", uploadId);
        field(form, boundary, "sequence", Long.toString(sequence));
        field(form, boundary, "chunkSha256", Sha256.ofBytes(data).hex());
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        form.writeBytes(data);
        form.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = TransferHttp.request(TransferHttp.at(base, TransferHttp.UPLOAD_PATH))
                .timeout(CALL_TIMEOUT).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(TransferHttp.UPLOAD_HEADER, ticket)
                .POST(HttpRequest.BodyPublishers.ofByteArray(form.toByteArray())).build();
        ChunkAckPayload acknowledgement = read(base, TransferHttp.send(client, request, base).body(),
                ChunkAckPayload.class);
        if (!Objects.equals(acknowledgement.sequence(), sequence)
                || !Objects.equals(acknowledgement.received(), expectedReceived)) {
            throw TransferHttp.failed(base, "InvalidChunkAcknowledgement");
        }
    }

    private static void field(ByteArrayOutputStream form, String boundary, String name, String value) {
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
                + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private <T> T read(URI base, InputStream body, Class<T> type) {
        try (body) {
            byte[] answer = body.readNBytes(MAX_ANSWER_BYTES + 1);
            if (answer.length > MAX_ANSWER_BYTES) {
                throw TransferHttp.failed(base, "AnswerTooLarge");
            }
            T value = json.readValue(answer, type);
            if (value == null) {
                throw TransferHttp.failed(base, "EmptyAnswer");
            }
            return value;
        } catch (IOException | JacksonException malformed) {
            throw TransferHttp.failed(base, malformed.getClass().getSimpleName(), malformed);
        }
    }
}
