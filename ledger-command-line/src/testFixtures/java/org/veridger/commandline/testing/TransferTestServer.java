// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * A plain HTTP server on a free loopback port, in this process, that plays the attachment transfer paths of the product
 * server for the CLI tests: a handler turns each request into a {@link Reply}, and every request is recorded for the test to
 * read back (the headers that were sent, the body).
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class TransferTestServer implements AutoCloseable {

    /** One recorded request; {@code headers} are keyed by the lower-case name. */
    public record Request(String method, String path, String query, Map<String, String> headers, byte[] body) {

        /** The text value of a field of a multipart body (the form fields of an upload chunk), or null if it has none. */
        public @Nullable String field(String name) {
            Matcher matcher = Pattern.compile("name=\"" + Pattern.quote(name) + "\"\r\n\r\n(.*?)\r\n--",
                    Pattern.DOTALL).matcher(StandardCharsets.ISO_8859_1.decode(java.nio.ByteBuffer.wrap(body)).toString());
            return matcher.find() ? matcher.group(1) : null;
        }

        /** The text value of a field that the multipart body must have. */
        public String requiredField(String name) {
            return Objects.requireNonNull(field(name), () -> "the multipart body has no field " + name);
        }

        /** The bytes of the file part of a multipart body. */
        public byte[] file() {
            String text = StandardCharsets.ISO_8859_1.decode(java.nio.ByteBuffer.wrap(body)).toString();
            String marker = "\r\n\r\n";
            int header = text.indexOf("name=\"file\"");
            int start = text.indexOf(marker, header) + marker.length();
            int end = text.indexOf("\r\n--", start);
            return java.util.Arrays.copyOfRange(body, start, end);
        }
    }

    /** What the handler answers. */
    public record Reply(int status, byte[] body, Map<String, String> headers) {

        public static Reply of(int status, byte[] body) {
            return new Reply(status, body, Map.of());
        }

        public static Reply json(int status, String json) {
            return new Reply(status, json.getBytes(StandardCharsets.UTF_8), Map.of("Content-Type", "application/json"));
        }

        public static Reply redirect(String location) {
            return new Reply(302, new byte[0], Map.of("Location", location));
        }

        /**
         * An answer that declares more bytes than it sends, then goes silent until the server is closed: a client that does
         * not give up by itself waits for it until the test ends.
         */
        public static Reply stalled(byte[] body) {
            return stalled(200, body);
        }

        /** As {@link #stalled(byte[])}, with another status. */
        public static Reply stalled(int status, byte[] body) {
            return new Reply(status, body, Map.of(DECLARED_LENGTH, Integer.toString(body.length + 10), STALL, ""));
        }

        /** An answer that declares more bytes than it sends and then closes the connection. */
        public static Reply truncated(byte[] body) {
            return new Reply(200, body, Map.of(DECLARED_LENGTH, Integer.toString(body.length + 10)));
        }
    }

    private static final String DECLARED_LENGTH = "X-Test-Declared-Length";
    private static final String STALL = "X-Test-Stall";

    private final HttpServer server;
    /** Counted down when the server is closed: it ends the silence of a stalled answer. */
    private final CountDownLatch closing = new CountDownLatch(1);
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());

    /** Starts the server; the handler may be called from several threads. */
    public static TransferTestServer start(Function<Request, Reply> handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        TransferTestServer self = new TransferTestServer(server);
        server.createContext("/", exchange -> {
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(java.util.Locale.ROOT),
                    values.getFirst()));
            Request request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getQuery(), Map.copyOf(headers), exchange.getRequestBody().readAllBytes());
            self.requests.add(request);
            Reply reply = handler.apply(request);
            String declared = reply.headers().get(DECLARED_LENGTH);
            reply.headers().forEach((name, value) -> {
                if (!DECLARED_LENGTH.equals(name) && !STALL.equals(name)) {
                    exchange.getResponseHeaders().add(name, value);
                }
            });
            exchange.sendResponseHeaders(reply.status(), declared != null ? Long.parseLong(declared)
                    : reply.body().length == 0 ? -1 : reply.body().length);
            try {
                if (reply.body().length > 0) {
                    exchange.getResponseBody().write(reply.body());
                    exchange.getResponseBody().flush();
                }
                if (reply.headers().containsKey(STALL)) {
                    self.untilClosed();
                }
                exchange.close();
            } catch (IOException shortBody) {
                // the server cannot finish a body shorter than the length it declared: the client sees the connection end
                exchange.getResponseBody().close();
            }
        });
        server.start();
        return self;
    }

    private void untilClosed() {
        try {
            closing.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** The address of the server, {@code http://127.0.0.1:<port>}. */
    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** The requests that arrived so far, in order. */
    public List<Request> requests() {
        synchronized (requests) {
            return List.copyOf(requests);
        }
    }

    @Override
    public void close() {
        closing.countDown();
        server.stop(0);
    }
}
