// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Pattern;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends raw file bytes to the Spring multipart endpoint using the same bearer as the MCP connection. */
final class MultipartChunkSender implements AutoCloseable {

    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private static final Pattern ERROR_TOKEN = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI endpoint;
    private final String bearer;
    private final JsonMapper json;

    MultipartChunkSender(URI mcpEndpoint, String token, JsonMapper json) {
        this.endpoint = mcpEndpoint.resolve("attachments/upload-chunk");
        this.bearer = "Bearer " + token;
        this.json = json;
    }

    void send(String uploadId, long sequence, long received, String sha256, byte[] data) {
        String boundary = UUID.randomUUID().toString();
        String fields = field(boundary, "uploadId", uploadId)
                + field(boundary, "sequence", Long.toString(sequence))
                + field(boundary, "chunkSha256", sha256)
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(TIMEOUT)
                .header("Authorization", bearer)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(BodyPublishers.concat(BodyPublishers.ofString(fields), BodyPublishers.ofByteArray(data),
                        BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException failure) {
            throw new FailureException(ErrorCode.MCP_UNREACHABLE, endpoint.toString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new FailureException(ErrorCode.MCP_FAILED, endpoint.toString(), "InterruptedException");
        }
        if (response.statusCode() != 200) {
            throw refusal(response);
        }
        try {
            JsonNode ack = json.readTree(response.body());
            if (ack.path("sequence").asLong(-1) == sequence && ack.path("received").asLong(-1) == received) {
                return;
            }
        } catch (JacksonException invalid) {
            throw new FailureException(ErrorCode.MCP_FAILED, endpoint.toString(), "Invalid chunk acknowledgement");
        }
        throw new FailureException(ErrorCode.MCP_FAILED, endpoint.toString(), "Unexpected chunk acknowledgement");
    }

    private FailureException refusal(HttpResponse<String> response) {
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            return new FailureException(ErrorCode.MCP_AUTHORIZATION_REFUSED, endpoint.toString());
        }
        String code = "HTTP_" + status;
        try {
            String candidate = json.readTree(response.body()).path("code").asString("");
            if (ERROR_TOKEN.matcher(candidate).matches()) {
                code = candidate;
            }
        } catch (JacksonException invalid) {
            return new FailureException(ErrorCode.ATTACHMENTS_TOOL_REFUSED, code, "HTTP " + status);
        }
        return new FailureException(ErrorCode.ATTACHMENTS_TOOL_REFUSED, code, "HTTP " + status);
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n";
    }

    @Override
    public void close() {
        http.close();
    }
}
