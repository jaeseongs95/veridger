// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.AttachmentsUploadCommand.BundleSent;
import org.veridger.cli.attachment.AttachmentsUploadCommand.FileSent;
import org.veridger.cli.attachment.AttachmentsUploadCommand.StagedFile;
import org.veridger.cli.attachment.AttachmentsUploadCommand.Staging;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Resumable file uploader for {@code ledger-cli attachments-send} and {@code attachments-upload send}. The signed upload
 * ticket that {@code artifact_begin} issued for a file is the only credential: where the server stands is read with
 * {@code GET /attachments/upload-chunk} and every chunk is sent with {@code POST /attachments/upload-chunk}, with no MCP
 * connection, no bearer token and no browser sign-in, so the bytes of a large file never pass through the context of a model.
 */
@Component
public class UploadClient {

    private static final Logger LOG = LoggerFactory.getLogger(UploadClient.class);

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
    private record UploadStatusPayload(String attachmentId, @Nullable Integer seq, @Nullable String state,
            @Nullable Long size, @Nullable String sha256, @Nullable Long received, @Nullable Long sequence,
            @Nullable String fileName) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ChunkAckPayload(@Nullable Long sequence, @Nullable Long received) {
    }

    private final TransferEndpoint endpoint;
    private final TransferHttp transfer;

    UploadClient(TransferEndpoint endpoint, TransferHttp transfer) {
        this.endpoint = endpoint;
        this.transfer = transfer;
    }

    /** Sends {@code file} to the staged {@code uploadId} at {@code urlOption} (or the default local server). */
    public Outcome send(Path file, String uploadId, String ticket, @Nullable String urlOption) {
        PreparedFile.Measure local = PreparedFile.measure(file);
        URI base = endpoint.resolve(urlOption);
        try (HttpClient client = TransferHttp.client()) {
            UploadStatusPayload status = readStatus(client, base, uploadId, ticket);
            String attachmentId = status.attachmentId();
            int seq = status.seq() == null ? 0 : status.seq();
            long received = status.received() == null ? 0L : status.received();
            if ("COMPLETED".equals(status.state())) {
                return new Sent(uploadId, attachmentId, seq, received);
            }
            if (status.size() == null || status.size() != local.size()
                    || !Objects.equals(status.sha256(), local.sha256())) {
                throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, String.valueOf(file),
                        "does not match declared size/sha256 on server; prepare and begin a new upload");
            }
            long sequence = status.sequence() == null ? 0L : status.sequence();
            return sendAndVerify(client, base, ticket, file, uploadId, attachmentId, seq, local, received, sequence);
        }
    }

    /** Checks the staged manifest before sending any data and resumes files at their server offsets. */
    BundleSent sendBundle(List<Path> paths, Staging staging, @Nullable String urlOption) {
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
                sendChunks(item.path(), item.local(), item.received(), item.sequence(),
                        (sequence, received, data) -> sendChunk(client, base, item.ticket(), item.uploadId(),
                                sequence, data, received));
                requireUnchanged(item.path(), item.local());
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
        return new PendingFile(file, local, entry.uploadId(), entry.uploadTicket(), status.received(), status.sequence(),
                new FileSent(index, fileName, local.size(), local.sha256()));
    }

    private record PendingFile(Path path, PreparedFile.Measure local, String uploadId, String ticket, long received,
            long sequence, FileSent result) {
    }

    private Outcome sendAndVerify(HttpClient client, URI base, String ticket, Path file, String uploadId,
            String attachmentId, int seq, PreparedFile.Measure local, long offset, long sequence) {
        Position acknowledged = new Position(offset, sequence);
        try {
            sendChunks(file, local, offset, sequence, (seqNo, received, data) -> {
                sendChunk(client, base, ticket, uploadId, seqNo, data, received);
                acknowledged.advance(received, seqNo + 1);
            });
            requireUnchanged(file, local);
            return new Sent(uploadId, attachmentId, seq, local.size());
        } catch (FailureException interrupted) {
            if (interrupted.code() == ErrorCode.ATTACHMENTS_TRANSFER_REFUSED) {
                throw interrupted;
            }
            LOG.debug("Chunk upload interrupted for {}; probing server status.", uploadId, interrupted);
            return stopped(client, base, ticket, uploadId, local.size(), interrupted.code().name(), acknowledged);
        }
    }

    /** How far the server acknowledged a file in this run: the bytes it holds and the number of the next chunk. */
    private static final class Position {
        private long received;
        private long nextSequence;

        Position(long received, long nextSequence) {
            this.received = received;
            this.nextSequence = nextSequence;
        }

        void advance(long newReceived, long newNextSequence) {
            received = newReceived;
            nextSequence = newNextSequence;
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

    /** Sends the bytes of the file that was measured, never of another one that took its place since. */
    private static void sendChunks(Path file, PreparedFile.Measure local, long startOffset, long firstSequence,
            ChunkSender sender) {
        long size = local.size();
        long offset = startOffset;
        long sequence = firstSequence;
        boolean more = offset < size;
        try (FileChannel channel = local.file().open(file)) {
            while (more) {
                int length = (int) Math.min(AttachmentProperties.CHUNK_BYTES, size - offset);
                byte[] data = TransferHttp.readChunk(channel, offset, length);
                sender.send(sequence, offset + data.length, data);
                offset += data.length;
                sequence++;
                more = offset < size;
            }
        } catch (EOFException shorter) {
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, shorter, String.valueOf(file),
                    "shorter than declared during upload");
        } catch (IOException cause) {
            LOG.debug("The file {} could not be read while sending chunks.", file, cause);
            throw new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, cause, String.valueOf(file),
                    cause.getClass().getSimpleName());
        }
    }

    /**
     * Where an interrupted upload stands: as the server tells it, or, when that question fails too, as far as the server
     * acknowledged chunks in this run, so the position a rerun resumes from is never lost.
     */
    private Outcome stopped(HttpClient client, URI base, String ticket, String uploadId, long size, String causeCode,
            Position acknowledged) {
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
            LOG.warn("The status of upload {} could not be read after the interruption; it stands where the server last "
                    + "acknowledged a chunk.", uploadId, probeFailed);
            return new Stopped(causeCode, acknowledged.received, acknowledged.nextSequence);
        }
    }

    private UploadStatusPayload readStatus(HttpClient client, URI base, String uploadId, String ticket) {
        return transfer.progress(client, base, TransferHttp.UPLOAD_PATH, "uploadId", uploadId, ticket,
                UploadStatusPayload.class);
    }

    /** Sends one chunk ({@link TransferHttp#sendChunk}: a busy server is asked again) and checks the acknowledgement. */
    private void sendChunk(HttpClient client, URI base, String ticket, String uploadId, long sequence, byte[] data,
            long expectedReceived) {
        ChunkAckPayload acknowledgement = transfer.sendChunk(client, base, TransferHttp.UPLOAD_PATH, ticket,
                new TransferHttp.Chunk("uploadId", uploadId, sequence, data), ChunkAckPayload.class);
        if (!Objects.equals(acknowledgement.sequence(), sequence)
                || !Objects.equals(acknowledgement.received(), expectedReceived)) {
            throw TransferHttp.failed(base, "InvalidChunkAcknowledgement");
        }
    }
}
