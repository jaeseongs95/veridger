// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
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

    private final TestHttp client = new TestHttp(TIMEOUT);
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
        return send(request("OPTIONS", path, List.of(Header.origin(origin),
                new Header("Access-Control-Request-Method", requestMethod),
                new Header("Access-Control-Request-Headers", requestHeaders))));
    }

    public Reply get(String path, Header... headers) {
        return send(request("GET", path, List.of(headers)));
    }

    public Reply post(String path, String contentType, String body, Header... headers) {
        return send(request("POST", path, List.of(headers)).header("Content-Type", contentType)
                .header("Accept", "application/json").body(body));
    }

    private TestHttp.Request request(String method, String path, List<Header> headers) {
        TestHttp.Request request = TestHttp.Request.of(method, URI.create(base + path));
        for (Header header : headers) {
            request = request.header(header.name(), header.value());
        }
        return request;
    }

    private Reply send(TestHttp.Request request) {
        try {
            TestHttp.Reply reply = client.send(request);
            return new Reply(reply.status(), reply.headers(), reply.text());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + request.uri(), failure);
        }
    }
}
