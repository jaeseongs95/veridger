// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;

/**
 * Sends a file of test results that {@code ledger_test_results} staged ({@code ledger-cli tests-upload send}) and reads where its
 * transfer stands ({@code ledger-cli tests-status}). The signed ticket of the staged file is the only credential: where the server
 * stands is read with {@code GET /tests/ingest-chunk} and every chunk is sent with {@code POST /tests/ingest-chunk} (the protocol of
 * {@link TransferHttp}, the one of the attachment chunks: a busy server is asked again), so the bytes
 * of the file never pass through the context of a model. A transfer that stops is resumed by running the same command again, from
 * the chunk the server holds.
 */
@Component
public class TestUploadClient {

    /** The staged file as the answer of {@code ledger_test_results} gives it, with the address the server gave or null. */
    public record Staging(String ingestId, long size, String sha256, String ticket, @Nullable String transferUrl) {

        @Override
        public String toString() {
            return "Staging[ingestId=" + ingestId + ", size=" + size + "]";
        }
    }

    /** Where the transfer of the staged file stands on the server: the bytes it holds and the next chunk it expects. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Progress(String ingestId, String state, long size, String sha256, long received, int sequence) {
    }

    private final TransferEndpoint endpoint;
    private final TransferHttp transfer;

    TestUploadClient(TransferEndpoint endpoint, TransferHttp transfer) {
        this.endpoint = endpoint;
        this.transfer = transfer;
    }

    /** Where the transfer of the staged file stands. */
    public Progress progress(Staging staging, @Nullable String urlOption) {
        URI base = endpoint.resolve(urlOption, staging.transferUrl());
        try (HttpClient client = TransferHttp.client()) {
            return checked(base, staging, readProgress(client, base, staging));
        }
    }

    /**
     * Sends {@code file} to the staged file from the chunk the server holds; answers where the transfer stands once every byte is
     * there. The file has to be the one that was declared: its size and SHA-256 are checked before any byte is sent, and again after
     * the last one.
     */
    public Progress send(Path file, Staging staging, @Nullable String urlOption) {
        PreparedFile.Measure local = PreparedFile.measure(file);
        if (local.size() != staging.size() || !Objects.equals(local.sha256(), staging.sha256())) {
            throw new UsageException(ErrorCode.TESTS_UPLOAD_MISMATCH, file.toString());
        }
        URI base = endpoint.resolve(urlOption, staging.transferUrl());
        try (HttpClient client = TransferHttp.client()) {
            Progress at = checked(base, staging, readProgress(client, base, staging));
            if (!"STAGED".equals(at.state())) {
                return at;
            }
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                while (at.received() < local.size()) {
                    int length = (int) Math.min(AttachmentProperties.CHUNK_BYTES, local.size() - at.received());
                    byte[] data = TransferHttp.readChunk(channel, at.received(), length);
                    Progress next = checked(base, staging, sendChunk(client, base, staging, at.sequence(), data));
                    if (next.sequence() != at.sequence() + 1 || next.received() != at.received() + length) {
                        throw TransferHttp.failed(base, "InvalidChunkAcknowledgement");
                    }
                    at = next;
                }
            } catch (IOException unreadable) {
                throw new UsageException(ErrorCode.TESTS_UPLOAD_MISMATCH, unreadable, file.toString());
            }
            if (!Objects.equals(local, PreparedFile.measure(file))) {
                throw new UsageException(ErrorCode.TESTS_UPLOAD_MISMATCH, file.toString());
            }
            return at;
        }
    }

    /** The answer of the server, held to the staged file: the same file, and a position inside it. */
    private static Progress checked(URI base, Staging staging, Progress progress) {
        if (!Objects.equals(progress.ingestId(), staging.ingestId()) || progress.size() != staging.size()
                || !Objects.equals(progress.sha256(), staging.sha256()) || progress.received() < 0
                || progress.received() > progress.size() || progress.sequence() < 0) {
            throw TransferHttp.failed(base, "InvalidProgress");
        }
        return progress;
    }

    private Progress readProgress(HttpClient client, URI base, Staging staging) {
        return transfer.progress(client, base, TransferHttp.TEST_INGEST_PATH, "ingestId", staging.ingestId(),
                staging.ticket(), Progress.class);
    }

    /** Sends one chunk; a busy server is asked again ({@link TransferHttp#sendChunk}). */
    private Progress sendChunk(HttpClient client, URI base, Staging staging, int sequence, byte[] data) {
        return transfer.sendChunk(client, base, TransferHttp.TEST_INGEST_PATH, staging.ticket(),
                new TransferHttp.Chunk("ingestId", staging.ingestId(), sequence, data), Progress.class);
    }
}
