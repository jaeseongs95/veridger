// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.FailureException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.value.Sha256;
import org.veridger.release.ResponseDeadline;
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
 * ({@link TransferHeader#CLIENT_VERSION}, {@link #request}); a server of another major version refuses it, and the refusal is told as
 * {@link ClientErrorCode#CLIENT_VERSION_UNSUPPORTED} with the major version of the server (docs/compatibility.md).
 *
 * <p>What the server answers, and so what this class has to read: a refusal of a business rule is the status of its category
 * with the JSON body {@code {"code": "<token>"}} on every transfer path and on the CI API alike, a refusal of the client version
 * is a 400 problem document with the properties {@code code} and {@code serverMajor}, and an infrastructure failure is a 503
 * ({@code McpHttpExceptionAdvice} of ledger-mcp-server). The two chunk paths store a chunk through the same append of the
 * attachment store, whose busy refusal is the 409 {@code ARTIFACT_BUSY} that the domain names the one upload code worth sending
 * again ({@code ArtifactRetry}), so both chunk paths retry it the same way ({@link #sendChunk}). The CI API stages, publishes and
 * syncs with no append, so its calls are sent once.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class TransferHttp {

    static final String DOWNLOAD_PATH = "/attachments/download";
    static final String UPLOAD_PATH = "/attachments/upload-chunk";
    static final String TEST_INGEST_PATH = "/tests/ingest-chunk";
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

    /** How long one call may take, from the request to the last byte of the answer, the upload of a chunk included. */
    static final Duration CALL_TIMEOUT = Duration.ofSeconds(120);

    /** A code is a token of the server; anything else in the field is not put in a message. */
    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,64}");
    /** The name of a field of the multipart body of a chunk. */
    private static final Pattern FIELD_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,63}");
    /** The value of a field of the multipart body of a chunk: an id, a number or a hexadecimal digest, never a line break. */
    private static final Pattern FIELD_VALUE = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final String BUSY = ConflictCode.ARTIFACT_BUSY.token();
    private static final String UNKNOWN = "-";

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
        public String toString() {
            return "Chunk[" + idField + "=" + id + ", sequence=" + sequence + ", bytes=" + data.length + "]";
        }
    }

    /** What the server answered one request with, before an answer that is not a success is told as a failure. */
    private sealed interface Exchange {
    }

    /** A {@code 2xx} answer, whose body is still to be read within the time of the exchange. */
    private record Answered(InputStream body) implements Exchange {
    }

    /** A {@code 5xx} answer: the server failed, the one answer worth sending a chunk again for besides a busy refusal. */
    private record ServerFailed(int status) implements Exchange {
    }

    /** Any other answer: a refusal, with the code the server named ({@link #UNKNOWN} when it named none) and server major when reported. */
    private record Refused(int status, String code, String serverMajor) implements Exchange {

        /** Whether the server is busy with the same file ({@code 409 ARTIFACT_BUSY}), the refusal that is asked again. */
        boolean busy() {
            return status == 409 && BUSY.equals(code);
        }
    }

    /** A chunk that the server did not take and that is worth sending again: it was busy, or it failed. */
    private static final class NotTaken extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient Exchange answer;

        NotTaken(Exchange answer) {
            this.answer = answer;
        }
    }

    private final JsonMapper json;
    /** The client with the connections of this process; a caller of a command may have given others ({@link HttpConnections}). */
    private final HttpClient client;
    /** The waits before a chunk that was not taken is sent again; when they end, no further try is made. */
    private final BackOff busyWaits;

    /** The waits of the product: three more tries, 1, 2 and 4 seconds apart. */
    static BackOff busyWaits() {
        ExponentialBackOff waits = new ExponentialBackOff(1_000, 2);
        waits.setMaxAttempts(3);
        return waits;
    }

    /** A request to {@code uri} that names the version of this program. */
    static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).header(TransferHeader.CLIENT_VERSION.wireName(), ProductVersion.current().text());
    }

    /** Whether the text is no signed ticket: missing, too long or of another form. */
    static boolean invalidTicket(@Nullable String ticket) {
        return ticket == null || ticket.length() > MAX_TICKET_LENGTH || !TICKET.matcher(ticket).matches();
    }

    static URI at(URI base, String path) {
        return URI.create(base + path);
    }

    static FailureException failed(URI base, String reason) {
        return new FailureException(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED, base.toString(), reason);
    }

    static FailureException failed(URI base, String reason, Throwable cause) {
        return new FailureException(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED, cause, base.toString(), reason);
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
     * Sends the request and hands the body of the answer on only when its status is 2xx; any other status is a refusal, with the
     * code the server named (when it did), and a transport failure is a failed transfer. The refusal of a server of another major
     * version is {@link ClientErrorCode#CLIENT_VERSION_UNSUPPORTED}. Nothing of the ticket is put in a message. The timeout of the
     * request limits the whole exchange: a read of the body fails once it is over.
     */
    InputStream send(HttpRequest request, URI base) {
        return send(request, base, limit(request));
    }

    /** As {@link #send(HttpRequest, URI)}, for an answer whose body may take longer than the timeout of the request. */
    InputStream send(HttpRequest request, URI base, Duration wholeExchange) {
        return switch (exchange(request, base, wholeExchange)) {
            case Answered answered -> answered.body();
            case ServerFailed failed -> throw failure(base, failed);
            case Refused refused -> throw failure(base, refused);
        };
    }

    private static Duration limit(HttpRequest request) {
        return request.timeout().orElse(CALL_TIMEOUT);
    }

    /** The request whose head must also arrive before the whole exchange is over. */
    private static HttpRequest within(ResponseDeadline deadline, HttpRequest request) throws HttpTimeoutException {
        Duration left = deadline.remaining();
        return request.timeout().filter(own -> own.compareTo(left) <= 0).isPresent() ? request
                : HttpRequest.newBuilder(request, (_, _) -> true).timeout(left).build();
    }

    /** Sends the request and sorts the answer; only a transport failure is thrown here. */
    private Exchange exchange(HttpRequest request, URI base, Duration wholeExchange) {
        ResponseDeadline deadline = ResponseDeadline.after(wholeExchange);
        HttpResponse<InputStream> response;
        try {
            response = HttpConnections.client(client).send(within(deadline, request), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException failure) {
            throw failed(base, failure.getClass().getSimpleName(), failure);
        } catch (IllegalArgumentException malformed) {
            // the client throws this for an answer whose Content-Length is no number
            throw failed(base, "InvalidAnswer", malformed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failed(base, "interrupted", interrupted);
        }
        int status = response.statusCode();
        InputStream body = deadline.guard(response.body());
        if (status / 100 == 2) {
            return new Answered(body);
        }
        Optional<JsonNode> refusal = refusal(body);
        if (status >= 500) {
            return new ServerFailed(status);
        }
        String code = refusal.map(answer -> answer.get("code")).filter(JsonNode::isString).map(JsonNode::asString)
                .filter(text -> CODE.matcher(text).matches()).orElse(UNKNOWN);
        String serverMajor = refusal.map(answer -> answer.get("serverMajor")).filter(JsonNode::canConvertToInt)
                .filter(JsonNode::isIntegralNumber).map(node -> Integer.toString(node.asInt())).orElse(UNKNOWN);
        return new Refused(status, code, serverMajor);
    }

    /** The failure of a {@code 5xx} answer, naming its status. */
    private static FailureException failure(URI base, ServerFailed failed) {
        return failed(base, "HTTP " + failed.status());
    }

    /** The failure of a refusal: a server of another major version, or a refusal with the status and the code it named. */
    private static FailureException failure(URI base, Refused refused) {
        if (CLIENT_VERSION_UNSUPPORTED.equals(refused.code())) {
            return new FailureException(ClientErrorCode.CLIENT_VERSION_UNSUPPORTED, base.toString(),
                    ProductVersion.current().text(), refused.serverMajor());
        }
        return new FailureException(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED, base.toString(),
                Integer.toString(refused.status()), refused.code());
    }

    /** {@code GET} of where the transfer of the staged file of {@code ticket} stands, at {@code path?idField=id}. */
    <T> T progress(URI base, String path, String idField, String id, String ticket, Class<T> type) {
        URI uri = at(base, path + "?" + idField + "=" + URLEncoder.encode(id, StandardCharsets.UTF_8));
        HttpRequest request = request(uri).timeout(CALL_TIMEOUT).header(TransferHeader.UPLOAD.wireName(), ticket).GET().build();
        return answer(base, send(request, base), type);
    }

    /**
     * Sends one chunk to {@code path} and reads the answer. A server that answers 409 {@code ARTIFACT_BUSY} (the same file is
     * being appended to) is asked again after a short wait ({@link #busyWaits()}); if it is still busy the transfer stops with
     * {@link ClientErrorCode#ATTACHMENTS_TRANSFER_BUSY}, which says that the same command resumes it. A failure of the server (a
     * {@code 5xx}, the one answer the server names worth sending again) is asked again after the same waits, and if it lasts the
     * transfer stops with that failure, which says the same: sending a chunk again is safe, as the server answers a chunk it has
     * already applied as applied. Every other refusal ends at once.
     */
    <T> T sendChunk(URI base, String path, String ticket, Chunk chunk, Class<T> type) {
        RetryTemplate tries = new RetryTemplate(RetryPolicy.builder().backOff(busyWaits).includes(NotTaken.class).build());
        try {
            return answer(base, tries.execute(() -> taken(base, chunkRequest(base, path, ticket, chunk))).body(), type);
        } catch (RetryException given) {
            throw givenUp(base, given);
        }
    }

    /** One try of a chunk: the answer of a success, {@link NotTaken} for one worth sending again, else the failure. */
    private Answered taken(URI base, HttpRequest request) {
        Exchange exchange = exchange(request, base, limit(request));
        return switch (exchange) {
            case Answered answered -> answered;
            case ServerFailed ignored -> throw new NotTaken(exchange);
            case Refused refused when refused.busy() -> throw new NotTaken(exchange);
            case Refused refused -> throw failure(base, refused);
        };
    }

    /** What the tries of one chunk ended with: the failure that no other try follows, or the last one of a chunk not taken. */
    private static RuntimeException givenUp(URI base, RetryException given) {
        Throwable last = given.getCause();
        if (last instanceof Error error) {
            throw error;
        }
        if (!(last instanceof NotTaken notTaken)) {
            return (RuntimeException) last;
        }
        // the wait before the next try was interrupted: the interrupt status is kept by the retry
        if (Thread.currentThread().isInterrupted()) {
            return failed(base, "interrupted", given);
        }
        return switch (notTaken.answer) {
            case ServerFailed failed -> failure(base, failed);
            case Refused refused -> new FailureException(ClientErrorCode.ATTACHMENTS_TRANSFER_BUSY, failure(base, refused),
                    base.toString(), Integer.toString(given.getRetryCount() + 1));
            case Answered answered -> throw new IllegalStateException("a chunk that was taken is not sent again");
        };
    }

    /** The multipart request of one chunk: its id, number and digest as fields, its bytes as the file part. */
    private static HttpRequest chunkRequest(URI base, String path, String ticket, Chunk chunk) {
        // the id comes from the server or from a saved answer of it; one this protocol would not send ends the transfer
        if (!FIELD_VALUE.matcher(chunk.id()).matches()) {
            throw failed(base, "InvalidStagedFileId");
        }
        String boundary = UUID.randomUUID().toString();
        ByteArrayOutputStream form = new ByteArrayOutputStream(chunk.data().length + 512);
        field(form, boundary, chunk.idField(), chunk.id());
        field(form, boundary, "sequence", Long.toString(chunk.sequence()));
        field(form, boundary, "chunkSha256", Sha256.ofBytes(chunk.data()).hex());
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        form.writeBytes(chunk.data());
        form.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return request(at(base, path)).timeout(CALL_TIMEOUT)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(TransferHeader.UPLOAD.wireName(), ticket)
                .POST(HttpRequest.BodyPublishers.ofByteArray(form.toByteArray())).build();
    }

    /**
     * Writes one field of the multipart body. The name and the value are written into the part as they are, so a name or a
     * value that could end the header or the part (a quote, a line break) is refused rather than written.
     *
     * @throws IllegalArgumentException when the name or the value is not one this protocol sends
     */
    static void field(ByteArrayOutputStream form, String boundary, String name, String value) {
        if (!FIELD_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("not a field name of a chunk: " + name);
        }
        if (!FIELD_VALUE.matcher(value).matches()) {
            throw new IllegalArgumentException("not a field value of a chunk for " + name);
        }
        form.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
                + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    /** The JSON answer of a success, read up to {@link #MAX_ANSWER_BYTES} and closed. */
    <T> T answer(URI base, InputStream body, Class<T> type) {
        byte[] bytes = bounded(base, body);
        try {
            // the JSON text null is a well-formed answer without a value
            T value = json.readerFor(type).readValue(bytes);
            if (value == null) {
                throw failed(base, "EmptyAnswer");
            }
            return value;
        } catch (JacksonException malformed) {
            throw failed(base, malformed.getClass().getSimpleName(), malformed);
        }
    }

    /**
     * The answer of a success as text, read up to {@link #MAX_ANSWER_BYTES} and closed. An answer that is not UTF-8 is a
     * failed transfer, never text with replacement characters.
     */
    String text(URI base, InputStream body) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bounded(base, body)))
                    .toString().strip();
        } catch (CharacterCodingException notUtf8) {
            throw failed(base, "AnswerNotUtf8", notUtf8);
        }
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
