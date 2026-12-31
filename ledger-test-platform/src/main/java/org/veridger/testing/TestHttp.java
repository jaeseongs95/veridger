// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * HTTP of a test to a running server: the one place of the tests that calls the HTTP client of the JDK. It sends what it is
 * given and answers what came: the status, every header and the bytes of the body. It follows no redirect, keeps no cookie,
 * repeats nothing and hides no failure. HTTP/1.1.
 */
public final class TestHttp implements AutoCloseable {

    private static final Pattern CHARSET = Pattern.compile("(?i)charset=\"?([^;\"\\s]+)");

    /** One header of a request. */
    public record Header(String name, String value) {
    }

    /**
     * A request.
     *
     * @param body    the bytes to send, or null for a request without a body
     * @param chunked sends the body without a {@code Content-Length}, as {@code Transfer-Encoding: chunked}
     */
    public record Request(String method, URI uri, List<Header> headers, byte @Nullable [] body, boolean chunked) {

        public static Request of(String method, URI uri) {
            return new Request(method, uri, List.of(), null, false);
        }

        /** The same request with another method. */
        public Request method(String other) {
            return new Request(other, uri, headers, body, chunked);
        }

        public Request header(String name, String value) {
            List<Header> all = new ArrayList<>(headers);
            all.add(new Header(name, value));
            return new Request(method, uri, List.copyOf(all), body, chunked);
        }

        public Request body(byte[] bytes) {
            return new Request(method, uri, headers, bytes, false);
        }

        public Request body(String text) {
            return body(text.getBytes(StandardCharsets.UTF_8));
        }

        public Request chunkedBody(String text) {
            return chunkedBody(text.getBytes(StandardCharsets.UTF_8));
        }

        public Request chunkedBody(byte[] bytes) {
            return new Request(method, uri, headers, bytes, true);
        }
    }

    /** Adds a header to a request that another client is about to send, for the customizer of that client. */
    public static void addHeader(HttpRequest.Builder request, String name, String value) {
        request.header(name, value);
    }

    /** A header of a request that another client is about to send; the builder stays as it is. */
    public static Optional<String> headerOf(HttpRequest.Builder request, String name) {
        return request.copy().build().headers().firstValue(name);
    }

    /** The headers of an answer; the names are compared without regard to case. */
    public record Headers(Map<String, List<String>> map) {

        public List<String> allValues(String name) {
            return map.entrySet().stream().filter(header -> header.getKey().equalsIgnoreCase(name))
                    .flatMap(header -> header.getValue().stream()).toList();
        }

        public Optional<String> firstValue(String name) {
            return allValues(name).stream().findFirst();
        }
    }

    /** An answer with its whole body. */
    public record Reply(int status, Headers headers, byte[] bytes) {

        /** The body in the character set that the answer names, else UTF-8. */
        public String text() {
            Charset charset = headers.firstValue("Content-Type").map(CHARSET::matcher).filter(Matcher::find)
                    .map(found -> Charset.forName(found.group(1))).orElse(StandardCharsets.UTF_8);
            return new String(bytes, charset);
        }
    }

    /** An answer whose body is read as it arrives (an event stream). Closing it gives the connection up. */
    public record Stream(int status, Headers headers, InputStream body) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            body.close();
        }
    }

    private final HttpClient client;
    private final Duration timeout;

    /** @param timeout the limit to connect, and for each request */
    public TestHttp(Duration timeout) {
        this(timeout, null);
    }

    /**
     * @param timeout the limit to connect, and for each request
     * @param from    the local address the requests are sent from, which the server sees as its peer; null: the system
     *                chooses
     */
    public TestHttp(Duration timeout, @Nullable InetAddress from) {
        this.timeout = timeout;
        HttpClient.Builder builder = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(timeout);
        this.client = (from == null ? builder : builder.localAddress(from)).build();
    }

    /** Whether a client of the product has ended, waiting for it at most {@code within}. */
    public static boolean ended(HttpClient client, Duration within) throws InterruptedException {
        return client.awaitTermination(within);
    }

    public Reply send(Request request) throws IOException, InterruptedException {
        return reply(client.send(wire(request), BodyHandlers.ofByteArray()));
    }

    public CompletableFuture<Reply> sendAsync(Request request) {
        return client.sendAsync(wire(request), BodyHandlers.ofByteArray()).thenApply(TestHttp::reply);
    }

    public Stream open(Request request) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = client.send(wire(request), BodyHandlers.ofInputStream());
        return new Stream(response.statusCode(), new Headers(response.headers().map()), response.body());
    }

    @Override
    public void close() {
        client.shutdownNow();
    }

    private static Reply reply(HttpResponse<byte[]> response) {
        return new Reply(response.statusCode(), new Headers(response.headers().map()), response.body());
    }

    private HttpRequest wire(Request request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri()).timeout(timeout);
        request.headers().forEach(header -> builder.header(header.name(), header.value()));
        return builder.method(request.method(), publisher(request)).build();
    }

    private static BodyPublisher publisher(Request request) {
        byte[] body = request.body();
        if (body == null) {
            return BodyPublishers.noBody();
        }
        BodyPublisher bytes = BodyPublishers.ofByteArray(body);
        // a publisher that does not know its length makes the client send no Content-Length
        return request.chunked() ? BodyPublishers.fromPublisher(bytes) : bytes;
    }
}
