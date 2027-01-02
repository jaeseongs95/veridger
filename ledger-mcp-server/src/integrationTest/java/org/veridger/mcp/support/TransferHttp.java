// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.ProductVersion;
import org.veridger.mcp.upload.TransferHeaders;
import org.veridger.testing.TestHttp;

/**
 * The HTTP of a file transfer as the local client sends it: chunks of an attachment or of a test file, the progress of an
 * upload, and downloads. A signed ticket is the only credential. A test that is about the request itself builds it from
 * {@link #request} and sends it with {@link #send}.
 */
public final class TransferHttp {

    public static final String UPLOAD_PATH = "/attachments/upload-chunk";
    public static final String DOWNLOAD_PATH = "/attachments/download";
    private static final String TEST_FILE_PATH = "/tests/ingest-chunk";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final TestHttp client = new TestHttp(TIMEOUT);
    private final String base;

    public TransferHttp(int port) {
        this.base = "http://localhost:" + port;
    }

    /** One chunk as the form fields carry it, and the path that takes it. */
    public record Chunk(String path, String idField, String id, long sequence, String sha256, byte[] bytes) {

        /** A chunk of a file of an attachment. */
        public static Chunk ofUpload(String uploadId, long sequence, byte[] bytes) {
            return new Chunk(UPLOAD_PATH, "uploadId", uploadId, sequence, AttachmentCalls.sha256(bytes), bytes);
        }

        /** A chunk of a file of test results or of a test manifest. */
        public static Chunk ofTestFile(String ingestId, long sequence, byte[] bytes) {
            return new Chunk(TEST_FILE_PATH, "ingestId", ingestId, sequence, AttachmentCalls.sha256(bytes), bytes);
        }

        /** Makes the request a POST of this chunk as a multipart form. */
        public TestHttp.Request on(TestHttp.Request request) {
            String boundary = UUID.randomUUID().toString();
            String form = field(boundary, idField, id) + field(boundary, "sequence", Long.toString(sequence))
                    + field(boundary, "chunkSha256", sha256)
                    + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                    + "Content-Type: application/octet-stream\r\n\r\n";
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.writeBytes(form.getBytes(StandardCharsets.UTF_8));
            body.writeBytes(bytes);
            body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            return request.method("POST").header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .body(body.toByteArray());
        }

        private static String field(String boundary, String name, String value) {
            return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
        }
    }

    /** The path and the query that ask for the progress of an upload. */
    public static String progressOf(String uploadId) {
        return UPLOAD_PATH + "?uploadId=" + uploadId;
    }

    /** A request that names no client version, as the clients before 15.0.0 sent it. */
    public TestHttp.Request requestWithoutVersion(String path) {
        return TestHttp.Request.of("GET", URI.create(base + path));
    }

    /** A request of a client of the version of the server: a GET until the test makes it something else. */
    public TestHttp.Request request(String path) {
        return requestWithoutVersion(path).header(TransferHeaders.CLIENT_VERSION, ProductVersion.current().text());
    }

    public HttpAnswer<String> send(TestHttp.Request request) throws IOException, InterruptedException {
        return HttpAnswer.text(client.send(request));
    }

    /** Sends one chunk with the ticket, or without any for null. */
    public HttpAnswer<String> post(@Nullable String ticket, Chunk chunk) throws IOException, InterruptedException {
        return send(chunk.on(withTicket(request(chunk.path()), TransferHeaders.UPLOAD, ticket)));
    }

    /** Sends a whole file as the body of one plain request, as {@code curl -T} does: it names no client version. */
    public HttpAnswer<String> put(@Nullable String ticket, byte[] file) throws IOException, InterruptedException {
        return put(ticket, file, null);
    }

    /** As {@link #put(String, byte[])}, naming {@code contentType} for the body, or none for null. */
    public HttpAnswer<String> put(@Nullable String ticket, byte[] file, @Nullable String contentType)
            throws IOException, InterruptedException {
        TestHttp.Request request = withTicket(requestWithoutVersion(UPLOAD_PATH), TransferHeaders.UPLOAD, ticket)
                .method("PUT").body(file);
        return send(contentType == null ? request : request.header("Content-Type", contentType));
    }

    /** Asks for the progress of the upload of an attachment file. */
    public HttpAnswer<String> uploadProgress(@Nullable String ticket, String uploadId)
            throws IOException, InterruptedException {
        return send(withTicket(request(progressOf(uploadId)), TransferHeaders.UPLOAD, ticket));
    }

    /** Asks for the progress of the upload of a test file. */
    public HttpAnswer<String> testFileProgress(@Nullable String ticket, String ingestId)
            throws IOException, InterruptedException {
        return send(withTicket(request(TEST_FILE_PATH + "?ingestId=" + ingestId), TransferHeaders.UPLOAD, ticket));
    }

    /** Downloads the file that the ticket names. */
    public HttpAnswer<byte[]> download(@Nullable String ticket) throws IOException, InterruptedException {
        return HttpAnswer.bytes(client.send(withTicket(request(DOWNLOAD_PATH), TransferHeaders.DOWNLOAD, ticket)));
    }

    private static TestHttp.Request withTicket(TestHttp.Request request, String header, @Nullable String ticket) {
        return ticket == null ? request : request.header(header, ticket);
    }
}
