// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;

/**
 * The HTTP side of an attachment transfer: the signed ticket is the only credential, sent in one header to one fixed path of
 * the server. No bearer token and no browser sign-in is involved, and redirects are never followed, so a ticket is never
 * passed on to another host (for example a sign-in page of a proxy in front of the server). Every request names the version
 * of this program ({@link #CLIENT_VERSION_HEADER}, {@link #request}); a server of another major version refuses it, and the
 * refusal is told as {@link ErrorCode#CLIENT_VERSION_UNSUPPORTED} with the major version of the server
 * (docs/compatibility.md).
 */
final class TransferHttp {

    static final String DOWNLOAD_PATH = "/attachments/download";
    static final String UPLOAD_PATH = "/attachments/upload-chunk";
    static final String DOWNLOAD_HEADER = "X-Veridger-Download";
    static final String UPLOAD_HEADER = "X-Veridger-Upload";
    static final String CLIENT_VERSION_HEADER = "X-Veridger-Client-Version";
    /** The code of the refusal of a server of another major version. */
    static final String CLIENT_VERSION_UNSUPPORTED = "CLIENT_VERSION_UNSUPPORTED";

    /** A signed ticket: two base64url parts. */
    static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    static final int MAX_TICKET_LENGTH = 2048;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    private static final Pattern ERROR_CODE = Pattern.compile("\"code\"\\s*:\\s*\"([A-Z0-9_]{1,64})\"");
    private static final Pattern SERVER_MAJOR = Pattern.compile("\"serverMajor\"\\s*:\\s*([0-9]{1,9})(?![0-9])");
    private static final int MAX_ERROR_BODY = 4096;
    private static final String UNKNOWN = "-";

    private TransferHttp() {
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

    /**
     * Sends the request and hands the answer on only when its status is 2xx; any other status is a refusal, with the code the
     * server named (when it did), and a transport failure is a failed transfer. The refusal of a server of another major
     * version is {@link ErrorCode#CLIENT_VERSION_UNSUPPORTED}. Nothing of the ticket is put in a message.
     */
    static HttpResponse<InputStream> send(HttpClient client, HttpRequest request, URI base) {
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
        String body = errorBody(response.body());
        if (status >= 500) {
            throw failed(base, "HTTP " + status);
        }
        String code = first(ERROR_CODE, body);
        if (CLIENT_VERSION_UNSUPPORTED.equals(code)) {
            throw new FailureException(ErrorCode.CLIENT_VERSION_UNSUPPORTED, base.toString(),
                    ProductVersion.current().text(), first(SERVER_MAJOR, body));
        }
        throw new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED, base.toString(), Integer.toString(status), code);
    }

    static FailureException failed(URI base, String reason) {
        return new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_FAILED, base.toString(), reason);
    }

    static FailureException failed(URI base, String reason, Throwable cause) {
        return new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_FAILED, cause, base.toString(), reason);
    }

    /** The start of an error body of the server, read up to a small limit and closed; empty when it cannot be read. */
    private static String errorBody(InputStream body) {
        try (body) {
            return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(body.readNBytes(MAX_ERROR_BODY))).toString();
        } catch (IOException unreadable) {
            return "";
        }
    }

    /** The first group of the first match of {@code pattern} in {@code body}, or a dash. */
    private static String first(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        return matcher.find() ? matcher.group(1) : UNKNOWN;
    }
}
