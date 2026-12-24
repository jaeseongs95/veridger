// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import io.modelcontextprotocol.spec.HttpHeaders;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The listening SSE stream of an MCP session ({@code GET /mcp}), read line by line on a thread of its own. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SseStream {

    /** The line put after the last one when the stream has ended; a failure to read it comes first as {@code failure: ...}. */
    public static final String END = "\u0000end-of-stream";

    /**
     * Opens the listening stream of {@code sessionId} on the server at {@code port} with the bearer {@code token} and returns
     * the queue its lines arrive in, {@link #END} after the last. The response must start within {@code deadline}; the stream
     * ends when the session is deleted or its stream is released.
     */
    public static BlockingQueue<String> listen(HttpClient http, int port, String sessionId, String token, Duration deadline) {
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        CompletableFuture<HttpResponse<Stream<String>>> response = http.sendAsync(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                        .header("Accept", "text/event-stream")
                        .header("Authorization", "Bearer " + token)
                        .header(HttpHeaders.MCP_SESSION_ID, sessionId)
                        .GET().build(), HttpResponse.BodyHandlers.ofLines());
        Thread.ofVirtual().start(() -> {
            try (Stream<String> body = response.get(deadline.toSeconds(), TimeUnit.SECONDS).body()) {
                body.forEach(lines::add);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                lines.add("failure: " + failure);
            } catch (ExecutionException | TimeoutException | UncheckedIOException failure) {
                lines.add("failure: " + failure);
            } finally {
                lines.add(END);
            }
        });
        return lines;
    }
}
