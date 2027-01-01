// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.AttachmentsUploadCommand.BundleSent;
import org.veridger.client.attachment.AttachmentsUploadCommand.FileSent;
import org.veridger.client.attachment.Staging.StagedFile;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.rule.TransferLimits;

/**
 * Resumable file uploader for {@code ledger-cli attachments-send} and {@code attachments-upload send}. The signed upload
 * ticket that {@code artifact_begin} issued for a file is the only credential: where the server stands is read with
 * {@code GET /attachments/upload-chunk} and every chunk is sent with {@code POST /attachments/upload-chunk}, with no MCP
 * connection, no bearer token and no browser sign-in, so the bytes of a large file never pass through the context of a model.
 */
@Component
@Lazy
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class UploadClient {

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

        /** Whether the server holds, under this upload, the file that was measured here. */
        boolean isOf(PreparedFile.Measure local) {
            return Objects.equals(local.size(), size) && Objects.equals(local.sha256(), sha256);
        }

        /** Whether the server names another file than the one that was measured here; what it leaves out says nothing. */
        boolean isOfAnother(PreparedFile.Measure local) {
            return size != null && size != local.size() || sha256 != null && !Objects.equals(sha256, local.sha256());
        }

        boolean isCompleted() {
            return Objects.equals(state, "COMPLETED");
        }

        int seqOrFirst() {
            return seq == null ? 0 : seq;
        }

        /** Where the upload stands; what the server leaves out is the start of the file. */
        Position position() {
            return new Position(received == null ? 0L : received, sequence == null ? 0L : sequence);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ChunkAckPayload(@Nullable Long sequence, @Nullable Long received) {
    }

    private final TransferEndpoint endpoint;
    private final TransferHttp transfer;

    /**
     * Sends {@code file} to the staged {@code uploadId} at {@code urlOption} (or the default local server).
     *
     * @param call takes a notice about an interruption whose place the server does not tell
     */
    public Outcome send(CommandCall call, Path file, String uploadId, String ticket, @Nullable String urlOption) {
        PreparedFile.Measure local = PreparedFile.measure(file);
        URI base = endpoint.resolve(urlOption);
        UploadStatusPayload status = readStatus(base, uploadId, ticket);
        if (!status.isOf(local)) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, String.valueOf(file),
                    "does not match declared size/sha256 on server; prepare and begin a new upload");
        }
        Position start = status.position();
        requireInside(file, local, start);
        if (status.isCompleted()) {
            return new Sent(uploadId, status.attachmentId(), status.seqOrFirst(), start.received());
        }
        return sendAndVerify(call, base, ticket, file, uploadId, status, local, start);
    }

    /** Checks the staged manifest before sending any data and resumes files at their server offsets. */
    BundleSent sendBundle(List<Path> paths, Staging staging, @Nullable String urlOption) {
        URI base = endpoint.resolve(urlOption, staging.transferUrl());
        List<PendingFile> pending = new ArrayList<>(paths.size());
        for (int index = 0; index < paths.size(); index++) {
            Path file = paths.get(index);
            StagedFile entry = staging.files().get(index);
            UploadStatusPayload status = readStatus(base, entry.uploadId(), entry.uploadTicket());
            PreparedFile.Measure local = PreparedFile.measure(file);
            pending.add(checkStagedFile(staging, index, file, entry, status, local));
        }
        List<FileSent> sent = new ArrayList<>(pending.size());
        for (PendingFile item : pending) {
            sendChunks(item.path(), item.local(), item.start(),
                    (sequence, received, data) -> sendChunk(base, item.ticket(), item.uploadId(),
                            sequence, data, received));
            requireUnchanged(item.path(), item.local());
            sent.add(item.result());
        }
        return new BundleSent(staging.attachmentId(), List.copyOf(sent));
    }

    private static PendingFile checkStagedFile(Staging staging, int index, Path file, StagedFile entry,
            UploadStatusPayload status, PreparedFile.Measure local) {
        String fileName = file.getFileName().toString();
        if (!Objects.equals(staging.attachmentId(), status.attachmentId())
                || !Objects.equals(index, status.seq()) || !Objects.equals(fileName, status.fileName())
                || !status.isOf(local)) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, file.toString(),
                    "does not match the staged attachment, name, size or SHA-256");
        }
        if (status.received() == null || status.sequence() == null) {
            throw invalidPosition(file);
        }
        Position start = status.position();
        requireInside(file, local, start);
        return new PendingFile(file, local, entry.uploadId(), entry.uploadTicket(), start,
                new FileSent(index, fileName, local.size(), local.sha256()));
    }

    /** No byte is sent from a place that the file does not have. */
    private static void requireInside(Path file, PreparedFile.Measure local, Position position) {
        if (!position.isInside(local)) {
            throw invalidPosition(file);
        }
    }

    private static UsageException invalidPosition(Path file) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, file.toString(),
                "server returned an invalid upload position");
    }

    private record PendingFile(Path path, PreparedFile.Measure local, String uploadId, String ticket, Position start,
            FileSent result) {
    }

    private Outcome sendAndVerify(CommandCall call, URI base, String ticket, Path file, String uploadId,
            UploadStatusPayload status, PreparedFile.Measure local, Position start) {
        AtomicReference<Position> acknowledged = new AtomicReference<>(start);
        try {
            sendChunks(file, local, start, (sequence, received, data) -> {
                sendChunk(base, ticket, uploadId, sequence, data, received);
                acknowledged.set(new Position(received, sequence + 1));
            });
            requireUnchanged(file, local);
            return new Sent(uploadId, status.attachmentId(), status.seqOrFirst(), local.size());
        } catch (FailureException interrupted) {
            if (interrupted.code() == ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED) {
                throw interrupted;
            }
            LOG.debug("Chunk upload interrupted for {}; probing server status.", uploadId, interrupted);
            return stopped(call, base, ticket, uploadId, local, interrupted.code().name(), acknowledged.get());
        }
    }

    /** How far the server has a file: the bytes it holds and the number of the next chunk. */
    private record Position(long received, long nextSequence) {

        boolean isInside(PreparedFile.Measure local) {
            return received >= 0 && received <= local.size() && nextSequence >= 0;
        }
    }

    private static void requireUnchanged(Path file, PreparedFile.Measure local) {
        if (!Objects.equals(local, PreparedFile.measure(file))) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, file.toString(),
                    ErrorPhrase.CHANGED_WHILE_SENT.text());
        }
    }

    @FunctionalInterface
    private interface ChunkSender {
        void send(long sequence, long received, byte[] data);
    }

    /** Sends the bytes of the file that was measured, never of another one that took its place since. */
    private static void sendChunks(Path file, PreparedFile.Measure local, Position start, ChunkSender sender) {
        long size = local.size();
        long offset = start.received();
        long sequence = start.nextSequence();
        boolean more = offset < size;
        try (FileChannel channel = local.file().open(file)) {
            while (more) {
                int length = (int) Math.min(TransferLimits.CHUNK_BYTES, size - offset);
                byte[] data = TransferHttp.readChunk(channel, offset, length);
                sender.send(sequence, offset + data.length, data);
                offset += data.length;
                sequence++;
                more = offset < size;
            }
        } catch (EOFException shorter) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, shorter, String.valueOf(file),
                    "shorter than declared during upload");
        } catch (IOException cause) {
            LOG.debug("The file {} could not be read while sending chunks.", file, cause);
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, cause, String.valueOf(file),
                    cause.getClass().getSimpleName());
        }
    }

    /**
     * Where an interrupted upload stands: as the server tells it, or, when that question fails too, as far as the server
     * acknowledged chunks in this run, so the position a rerun resumes from is never lost.
     */
    private Outcome stopped(CommandCall call, URI base, String ticket, String uploadId, PreparedFile.Measure local, String causeCode,
            Position acknowledged) {
        try {
            UploadStatusPayload status = readStatus(base, uploadId, ticket);
            Position position = status.position();
            if (position.isInside(local)) {
                boolean everyByte = position.nextSequence() > 0L && position.received() == local.size()
                        && !status.isOfAnother(local);
                return everyByte || status.isCompleted() && status.isOf(local)
                        ? new Sent(uploadId, status.attachmentId(), status.seqOrFirst(), position.received())
                        : new Stopped(causeCode, position.received(), position.nextSequence());
            }
            LOG.debug("The server names no place of upload {}: {}.", uploadId, position);
        } catch (FailureException probeFailed) {
            LOG.debug("The status of upload {} could not be read.", uploadId, probeFailed);
        }
        call.output().warn(call.messages().get("attachments-send.warn.status-unread", uploadId));
        return new Stopped(causeCode, acknowledged.received(), acknowledged.nextSequence());
    }

    private UploadStatusPayload readStatus(URI base, String uploadId, String ticket) {
        return transfer.progress(base, TransferHttp.UPLOAD_PATH, "uploadId", uploadId, ticket,
                UploadStatusPayload.class);
    }

    /** Sends one chunk ({@link TransferHttp#sendChunk}: a busy server is asked again) and checks the acknowledgement. */
    private void sendChunk(URI base, String ticket, String uploadId, long sequence, byte[] data,
            long expectedReceived) {
        ChunkAckPayload acknowledgement = transfer.sendChunk(base, TransferHttp.UPLOAD_PATH, ticket,
                new TransferHttp.Chunk("uploadId", uploadId, sequence, data), ChunkAckPayload.class);
        if (!Objects.equals(acknowledgement.sequence(), sequence)
                || !Objects.equals(acknowledgement.received(), expectedReceived)) {
            throw TransferHttp.failed(base, "InvalidChunkAcknowledgement");
        }
    }
}
