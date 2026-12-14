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
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.domain.value.Sha256;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a file of test results that {@code ledger_test_results} staged ({@code ledger-cli tests-upload send}) and reads where its
 * transfer stands ({@code ledger-cli tests-status}). The signed ticket of the staged file is the only credential: where the server
 * stands is read with {@code GET /tests/ingest-chunk} and every chunk is sent with {@code POST /tests/ingest-chunk}, so the bytes
 * of the file never pass through the context of a model. A transfer that stops is resumed by running the same command again, from
 * the chunk the server holds.
 */
@Component
public class TestUploadClient {

    static final String PATH = "/tests/ingest-chunk";

    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(120);
    /** An answer of this server is a few hundred bytes; anything much larger is not one. */
    private static final int MAX_ANSWER_BYTES = 65_536;

    /** The staged file as the answer of {@code ledger_test_results} gives it, with the address the server gave or null. */
    public record Staging(String ingestId, long size, String sha256, String ticket, String transferUrl) {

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
    private final JsonMapper json;

    TestUploadClient(TransferEndpoint endpoint, JsonMapper json) {
        this.endpoint = endpoint;
        this.json = json;
    }

    /** Where the transfer of the staged file stands. */
    public Progress progress(Staging staging, String urlOption) {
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
    public Progress send(Path file, Staging staging, String urlOption) {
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
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
                while (at.received() < local.size()) {
                    int length = (int) Math.min(AttachmentProperties.CHUNK_BYTES, local.size() - at.received());
                    byte[] data = readAt(file, channel, at.received(), length);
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
        URI uri = TransferHttp.at(base, PATH + "?ingestId=" + URLEncoder.encode(staging.ingestId(), StandardCharsets.UTF_8));
        HttpRequest request = TransferHttp.request(uri).timeout(CALL_TIMEOUT)
                .header(TransferHttp.UPLOAD_HEADER, staging.ticket()).GET().build();
        return read(base, TransferHttp.send(client, request, base).body());
    }

    private Progress sendChunk(HttpClient client, URI base, Staging staging, int sequence, byte[] data) {
        String boundary = UUID.randomUUID().toString();
        ByteArrayOutputStream form = new ByteArrayOutputStream(data.length + 512);
        field(form, boundary, "ingestId", staging.ingestId());
        field(form, boundary, "sequence", Integer.toString(sequence));
        field(form, boundary, "chunkSha256", Sha256.ofBytes(data).hex());
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        form.writeBytes(data);
        form.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = TransferHttp.request(TransferHttp.at(base, PATH)).timeout(CALL_TIMEOUT)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(TransferHttp.UPLOAD_HEADER, staging.ticket())
                .POST(HttpRequest.BodyPublishers.ofByteArray(form.toByteArray())).build();
        return read(base, TransferHttp.send(client, request, base).body());
    }

    private static void field(ByteArrayOutputStream form, String boundary, String name, String value) {
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
                + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readAt(Path file, FileChannel channel, long offset, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) < 0) {
                throw new UsageException(ErrorCode.TESTS_UPLOAD_MISMATCH, file.toString());
            }
        }
        return buffer.array();
    }

    private Progress read(URI base, InputStream body) {
        try (body) {
            byte[] answer = body.readNBytes(MAX_ANSWER_BYTES + 1);
            if (answer.length > MAX_ANSWER_BYTES) {
                throw TransferHttp.failed(base, "AnswerTooLarge");
            }
            Progress value = json.readValue(answer, Progress.class);
            if (value == null) {
                throw TransferHttp.failed(base, "EmptyAnswer");
            }
            return value;
        } catch (IOException | JacksonException malformed) {
            throw TransferHttp.failed(base, malformed.getClass().getSimpleName(), malformed);
        }
    }
}
