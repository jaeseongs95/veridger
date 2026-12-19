// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.value.Sha256;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one definition of the HTTP protocol of the transfers of this tool, for every client of it: the attachment chunks
 * ({@link UploadClient}, {@link #UPLOAD_PATH}), the chunks of a file of test results ({@link TestUploadClient},
 * {@link #TEST_INGEST_PATH}), the JSON calls of the CI API ({@link CiUploadClient}) and the download
 * ({@link AttachmentsDownloadCommand}). It holds the request headers, the reading of a file chunk, the multipart body of a
 * chunk, the retry of a busy chunk, the bounded reading of an answer and the reading of the code of a refusal.
 *
 * <p>A signed ticket is the only credential of a chunk or a download, sent in one header to one fixed path of the server. No
 * bearer token and no browser sign-in is involved, and redirects are never followed, so a ticket is never passed on to another
 * host (for example a sign-in page of a proxy in front of the server). Every request names the version of this program
 * ({@link #CLIENT_VERSION_HEADER}, {@link #request}); a server of another major version refuses it, and the refusal is told as
 * {@link ErrorCode#CLIENT_VERSION_UNSUPPORTED} with the major version of the server (docs/compatibility.md).
 *
 * <p>What the server answers, and so what this class has to read: a refusal of a business rule is the status of its category
 * with the JSON body {@code {"code": "<token>"}} on every transfer path and on the CI API alike, a refusal of the client version
 * is a 400 problem document with the properties {@code code} and {@code serverMajor}, and an infrastructure failure is a 503
 * ({@code McpHttpExceptionAdvice} of ledger-mcp-server). The two chunk paths store a chunk through the same append of the
 * attachment store, whose busy refusal is the 409 {@code ARTIFACT_BUSY} that the domain names the one upload code worth sending
 * again ({@code ArtifactRetry}), so both chunk paths retry it the same way ({@link #sendChunk}). The CI API stages, publishes and
 * syncs with no append, so its calls are sent once.
 */
@Component
final class TransferHttp {

    static final String DOWNLOAD_PATH = "/attachments/download";
    static final String UPLOAD_PATH = "/attachments/upload-chunk";
    static final String TEST_INGEST_PATH = "/tests/ingest-chunk";
    static final String DOWNLOAD_HEADER = "X-Veridger-Download";
    static final String UPLOAD_HEADER = "X-Veridger-Upload";
    static final String CLIENT_VERSION_HEADER = "X-Veridger-Client-Version";
    /** The code of the refusal of a server of another major version. */
    static final String CLIENT_VERSION_UNSUPPORTED = "CLIENT_VERSION_UNSUPPORTED";

    /** A signed ticket: two base64url parts. */
    static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    static final int MAX_TICKET_LENGTH = 2048;

    /**
     * The longest answer of the server that is read, of a success and of a refusal alike, on every path. The largest answer
     * of the server is the staging of a file of the CI API (a ticket of at most {@link #MAX_TICKET_LENGTH} characters and a few
     * short fields) or the answer of a manifest sync (at most 50 milestone ids): a few kilobytes. Anything larger is no answer of
     * this server.
     */
    static final int MAX_ANSWER_BYTES = 65_536;

    /** How long one call may take, the upload of a chunk included. */
    static final Duration CALL_TIMEOUT = Duration.ofSeconds(120);

    /** The reason of a transfer failure that is a {@code 5xx} answer of the server, followed by its status. */
    private static final String SERVER_FAILURE_PREFIX = "HTTP ";
    /**
     * The waits before a busy chunk, or one the server failed on, is sent again: three more tries, 1, 2 and 4 seconds apart.
     */
    static final List<Duration> BUSY_WAITS = List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    /** A code is a token of the server; anything else in the field is not put in a message. */
    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,64}");
    private static final String BUSY = ConflictCode.ARTIFACT_BUSY.token();
    private static final String UNKNOWN = "-";

    /** The wait before a busy chunk is sent again; a seam for the tests of the wait. */
    @FunctionalInterface
    interface Pause {
        void sleep(Duration wait) throws InterruptedException;
    }

    /**
     * One chunk of a staged file: the field that names the file, its id, the number of the chunk and its bytes. Two chunks are
     * equal when their bytes are, and the text of a chunk gives the number of its bytes, never the bytes.
     */
    record Chunk(String idField, String id, long sequence, byte[] data) {

        @Override
        public boolean equals(Object other) {
            return other instanceof Chunk(String otherField, String otherId, long otherSequence, byte[] otherData)
                    && sequence == otherSequence && Objects.equals(idField, otherField) && Objects.equals(id, otherId)
                    && Arrays.equals(data, otherData);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(idField, id, sequence) + Arrays.hashCode(data);
        }

        @Override
        public @NonNull String toString() {
            return "Chunk[" + idField + "=" + id + ", sequence=" + sequence + ", bytes=" + data.length + "]";
        }
    }

    private final JsonMapper json;
    private final Pause pause;

    @Autowired
    TransferHttp(JsonMapper json) {
        this(json, Thread::sleep);
    }

    TransferHttp(JsonMapper json, Pause pause) {
        this.json = json;
        this.pause = pause;
    }

    static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** A request to {@code uri} that names the version of this program. */
    static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).header(CLIENT_VERSION_HEADER, ProductVersion.current().text());
    }

    static boolean validTicket(String ticket) {
        return ticket != null && ticket.length() <= MAX_TICKET_LENGTH && TICKET.matcher(ticket).matches();
    }

    static URI at(URI base, String path) {
        return URI.create(base + path);
    }

    static FailureException failed(URI base, String reason) {
        return new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_FAILED, base.toString(), reason);
    }

    static FailureException failed(URI base, String reason, Throwable cause) {
        return new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_FAILED, cause, base.toString(), reason);
    }

    /**
     * Reads {@code length} bytes of the file at {@code offset}.
     *
     * @throws EOFException when the file ends before them (it became shorter than it was declared)
     */
    static byte[] readChunk(FileChannel channel, long offset, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) < 0) {
                throw new EOFException("the file ends at " + (offset + buffer.position()));
            }
        }
        return buffer.array();
    }

    /**
     * Sends the request and hands the answer on only when its status is 2xx; any other status is a refusal, with the code the
     * server named (when it did), and a transport failure is a failed transfer. The refusal of a server of another major
     * version is {@link ErrorCode#CLIENT_VERSION_UNSUPPORTED}. Nothing of the ticket is put in a message.
     */
    HttpResponse<InputStream> send(HttpClient client, HttpRequest request, URI base) {
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException failure) {
            throw failed(base, failure.getClass().getSimpleName(), failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failed(base, "interrupted", interrupted);
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return response;
        }
        Optional<JsonNode> refusal = refusal(response.body());
        if (status >= 500) {
            throw failed(base, SERVER_FAILURE_PREFIX + status);
        }
        String code = refusal.map(body -> body.get("code")).filter(JsonNode::isString).map(JsonNode::asString)
                .filter(text -> CODE.matcher(text).matches()).orElse(UNKNOWN);
        if (CLIENT_VERSION_UNSUPPORTED.equals(code)) {
            String serverMajor = refusal.map(body -> body.get("serverMajor")).filter(JsonNode::canConvertToInt)
                    .filter(JsonNode::isIntegralNumber).map(node -> Integer.toString(node.asInt())).orElse(UNKNOWN);
            throw new FailureException(ErrorCode.CLIENT_VERSION_UNSUPPORTED, base.toString(),
                    ProductVersion.current().text(), serverMajor);
        }
        throw new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED, base.toString(), Integer.toString(status), code);
    }

    /** {@code GET} of where the transfer of the staged file of {@code ticket} stands, at {@code path?idField=id}. */
    <T> T progress(HttpClient client, URI base, String path, String idField, String id, String ticket, Class<T> type) {
        URI uri = at(base, path + "?" + idField + "=" + URLEncoder.encode(id, StandardCharsets.UTF_8));
        HttpRequest request = request(uri).timeout(CALL_TIMEOUT).header(UPLOAD_HEADER, ticket).GET().build();
        return answer(base, send(client, request, base).body(), type);
    }

    /**
     * Sends one chunk to {@code path} and reads the answer. A server that answers 409 {@code ARTIFACT_BUSY} (the same file is
     * being appended to) is asked again after a short wait ({@link #BUSY_WAITS}); if it is still busy the transfer stops with
     * {@link ErrorCode#ATTACHMENTS_TRANSFER_BUSY}, which says that the same command resumes it. A failure of the server (a
     * {@code 5xx}, the one answer the server names worth sending again) is asked again after the same waits, and if it lasts the
     * transfer stops with that failure, which says the same: sending a chunk again is safe, as the server answers a chunk it has
     * already applied as applied. Every other refusal ends at once.
     */
    <T> T sendChunk(HttpClient client, URI base, String path, String ticket, Chunk chunk, Class<T> type) {
        for (int retry = 0;; retry++) {
            try {
                return sendChunkOnce(client, base, path, ticket, chunk, type);
            } catch (FailureException refused) {
                boolean busy = isBusy(refused);
                if (!busy && !isServerFailure(refused)) {
                    throw refused;
                }
                if (retry == BUSY_WAITS.size()) {
                    if (!busy) {
                        throw refused;
                    }
                    throw new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_BUSY, refused, base.toString(),
                            Integer.toString(retry + 1));
                }
                pause(BUSY_WAITS.get(retry), base);
            }
        }
    }

    private <T> T sendChunkOnce(HttpClient client, URI base, String path, String ticket, Chunk chunk, Class<T> type) {
        String boundary = UUID.randomUUID().toString();
        ByteArrayOutputStream form = new ByteArrayOutputStream(chunk.data().length + 512);
        field(form, boundary, chunk.idField(), chunk.id());
        field(form, boundary, "sequence", Long.toString(chunk.sequence()));
        field(form, boundary, "chunkSha256", Sha256.ofBytes(chunk.data()).hex());
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        form.writeBytes(chunk.data());
        form.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = request(at(base, path)).timeout(CALL_TIMEOUT)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary).header(UPLOAD_HEADER, ticket)
                .POST(HttpRequest.BodyPublishers.ofByteArray(form.toByteArray())).build();
        return answer(base, send(client, request, base).body(), type);
    }

    private static void field(ByteArrayOutputStream form, String boundary, String name, String value) {
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
                + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isServerFailure(FailureException failed) {
        List<String> arguments = failed.arguments();
        return failed.code() == ErrorCode.ATTACHMENTS_TRANSFER_FAILED && arguments.size() > 1
                && arguments.get(1).startsWith(SERVER_FAILURE_PREFIX);
    }

    private static boolean isBusy(FailureException refused) {
        List<String> arguments = refused.arguments();
        return refused.code() == ErrorCode.ATTACHMENTS_TRANSFER_REFUSED && arguments.size() > 2
                && "409".equals(arguments.get(1)) && BUSY.equals(arguments.get(2));
    }

    private void pause(Duration wait, URI base) {
        try {
            pause.sleep(wait);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failed(base, "interrupted", interrupted);
        }
    }

    /** The JSON answer of a success, read up to {@link #MAX_ANSWER_BYTES} and closed. */
    <T> T answer(URI base, InputStream body, Class<T> type) {
        byte[] bytes = bounded(base, body);
        try {
            T value = json.readValue(bytes, type);
            if (value == null) {
                throw failed(base, "EmptyAnswer");
            }
            return value;
        } catch (JacksonException malformed) {
            throw failed(base, malformed.getClass().getSimpleName(), malformed);
        }
    }

    /** The answer of a success as text, read up to {@link #MAX_ANSWER_BYTES} and closed. */
    String text(URI base, InputStream body) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bounded(base, body))).toString().strip();
    }

    private static byte[] bounded(URI base, InputStream body) {
        try (body) {
            byte[] bytes = body.readNBytes(MAX_ANSWER_BYTES + 1);
            if (bytes.length > MAX_ANSWER_BYTES) {
                throw failed(base, "AnswerTooLarge");
            }
            return bytes;
        } catch (IOException unreadable) {
            throw failed(base, unreadable.getClass().getSimpleName(), unreadable);
        }
    }

    /**
     * The JSON object of a refusal, read up to {@link #MAX_ANSWER_BYTES} and closed; empty when the body cannot be read, is
     * larger, or is no JSON object (a refusal of a proxy in front of the server, for example).
     */
    private Optional<JsonNode> refusal(InputStream body) {
        try (body) {
            byte[] bytes = body.readNBytes(MAX_ANSWER_BYTES + 1);
            if (bytes.length > MAX_ANSWER_BYTES) {
                return Optional.empty();
            }
            return Optional.ofNullable(json.readTree(bytes)).filter(JsonNode::isObject);
        } catch (IOException | JacksonException unreadable) {
            return Optional.empty();
        }
    }
}
