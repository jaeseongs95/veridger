// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.List;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.testing.TestHttp;

/**
 * Plain HTTP to the running server with any method and content type, for the cases about what a browser sends: an
 * Origin header, a CORS preflight ({@code OPTIONS} with {@code Access-Control-Request-*}), a cookie, a form body.
 */
public final class BrowserHttp {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(TIMEOUT).build();
    private final String base;

    public BrowserHttp(int port) {
        this.base = "http://127.0.0.1:" + port;
    }

    /** A CORS preflight of a POST with a JSON body from the origin. */
    public Reply preflight(String path, String origin) {
        return preflight(path, origin, "POST", "content-type");
    }

    /** A CORS preflight with explicit requested method and headers from the origin. */
    public Reply preflight(String path, String origin, String requestMethod, String requestHeaders) {
        return send(request(path, List.of(Header.origin(origin),
                new Header("Access-Control-Request-Method", requestMethod),
                new Header("Access-Control-Request-Headers", requestHeaders)))
                .method("OPTIONS", BodyPublishers.noBody()).build());
    }

    public Reply get(String path, Header... headers) {
        return send(request(path, List.of(headers)).GET().build());
    }

    public Reply post(String path, String contentType, String body, Header... headers) {
        return send(request(path, List.of(headers)).header("Content-Type", contentType)
                .header("Accept", "application/json").POST(BodyPublishers.ofString(body)).build());
    }

    private HttpRequest.Builder request(String path, List<Header> headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(TIMEOUT);
        headers.forEach(header -> builder.header(header.name(), header.value()));
        return builder;
    }

    private Reply send(HttpRequest request) {
        try {
            var response = client.send(request, BodyHandlers.ofString());
            return new Reply(response.statusCode(), new TestHttp.Headers(response.headers().map()), response.body());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + request.uri(), failure);
        }
    }
}
