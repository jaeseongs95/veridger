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
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;

/**
 * The HTTP side of an attachment transfer: the signed ticket is the only credential, sent in one header to one fixed path of
 * the server. No bearer token and no browser sign-in is involved, and redirects are never followed, so a ticket is never
 * passed on to another host (for example a sign-in page of a proxy in front of the server).
 */
final class TransferHttp {

    static final String DOWNLOAD_PATH = "/attachments/download";
    static final String UPLOAD_PATH = "/attachments/upload-chunk";
    static final String DOWNLOAD_HEADER = "X-Veridger-Download";
    static final String UPLOAD_HEADER = "X-Veridger-Upload";

    /** A signed ticket: two base64url parts. */
    static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    static final int MAX_TICKET_LENGTH = 2048;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    private static final Pattern ERROR_CODE = Pattern.compile("\"code\"\\s*:\\s*\"([A-Z0-9_]{1,64})\"");
    private static final int MAX_ERROR_BODY = 4096;

    private TransferHttp() {
    }

    static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    static boolean validTicket(String ticket) {
        return ticket != null && ticket.length() <= MAX_TICKET_LENGTH && TICKET.matcher(ticket).matches();
    }

    static URI at(URI base, String path) {
        return URI.create(base + path);
    }

    /**
     * Sends the request and hands the answer on only when its status is 2xx; any other status is a refusal, with the code the
     * server named (when it did), and a transport failure is a failed transfer. Nothing of the ticket is put in a message.
     */
    static HttpResponse<InputStream> send(HttpClient client, HttpRequest request, URI base) {
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException failure) {
            throw failed(base, failure.getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failed(base, "interrupted");
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return response;
        }
        String code = errorCode(response.body());
        if (status >= 500) {
            throw failed(base, "HTTP " + status);
        }
        throw new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED, base.toString(), Integer.toString(status),
                code);
    }

    static FailureException failed(URI base, String reason) {
        return new FailureException(ErrorCode.ATTACHMENTS_TRANSFER_FAILED, base.toString(), reason);
    }

    /** The {@code code} of a JSON error body of the server, or a dash; the body is read up to a small limit and closed. */
    private static String errorCode(InputStream body) {
        try (body) {
            Matcher matcher = ERROR_CODE.matcher(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(body.readNBytes(MAX_ERROR_BODY))));
            return matcher.find() ? matcher.group(1) : "-";
        } catch (IOException unreadable) {
            return "-";
        }
    }
}
