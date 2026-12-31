// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import io.modelcontextprotocol.spec.HttpHeaders;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.testing.TestHttp;

/** The listening SSE stream of an MCP session ({@code GET /mcp}), read line by line on a thread of its own. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SseStream {

    /** The line put after the last one when the stream has ended; a failure to read it comes first as {@code failure: ...}. */
    public static final String END = "\u0000end-of-stream";

    /**
     * Opens the listening stream of {@code sessionId} on the server at {@code port} with the bearer {@code token} and returns
     * the queue its lines arrive in, {@link #END} after the last. The response must start within the time limit of
     * {@code http}; the stream ends when the session is deleted or its stream is released.
     */
    public static BlockingQueue<String> listen(TestHttp http, int port, String sessionId, String token) {
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        TestHttp.Request request = TestHttp.Request.of("GET", URI.create("http://127.0.0.1:" + port + "/mcp"))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + token)
                .header(HttpHeaders.MCP_SESSION_ID, sessionId);
        Thread.ofVirtual().start(() -> {
            try (TestHttp.Stream stream = http.open(request);
                    BufferedReader body = new BufferedReader(
                            new InputStreamReader(stream.body(), StandardCharsets.UTF_8))) {
                body.lines().forEach(lines::add);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                lines.add("failure: " + failure);
            } catch (IOException | UncheckedIOException failure) {
                lines.add("failure: " + failure);
            } finally {
                lines.add(END);
            }
        });
        return lines;
    }
}
