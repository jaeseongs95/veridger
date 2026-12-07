// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;

/**
 * MSC-03 over HTTP: a session that has not opened its listening stream ({@code GET /mcp}) when the tools change gets
 * {@code notifications/tools/list_changed} as soon as it opens the stream, before any later notification, so its tool
 * list does not stay stale until the next change.
 */
@McpServerTest
class MissedListChangeTest {

    private static final Duration DEADLINE = Duration.ofSeconds(30);
    private static final String END = "\u0000end-of-stream";

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15)).build();

    @Test
    @DisplayName("MSC-03: a tools change made after initialize and before the listening stream opens reaches the session on that stream, before a notification sent after it opened")
    void aChangeBeforeTheStreamReachesItWhenItOpens(ApplicationContext context, RawHttp rawHttp) throws Exception {
        BoundedStreamableServerTransportProvider transport = context
                .getBean(BoundedStreamableServerTransportProvider.class);
        int port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        String sessionId = rawHttp.openSession(Header.bearer(McpTestSettings.TOKEN));
        assertThat(transport.hasListeningStream(sessionId)).isFalse();

        context.getBean(McpSyncServer.class).notifyToolsListChanged();

        BlockingQueue<String> lines = listen(port, sessionId);
        Awaitility.await("the listening stream of the session").atMost(DEADLINE).pollInterval(Duration.ofMillis(10))
                .until(() -> transport.hasListeningStream(sessionId));
        transport.notifyClients(McpSchema.METHOD_NOTIFICATION_MESSAGE, Map.of("marker", "after-open")).block();

        List<String> before = new ArrayList<>();
        String line = lines.poll(DEADLINE.toSeconds(), TimeUnit.SECONDS);
        while (line != null && !END.equals(line) && !line.contains("after-open")) {
            if (line.startsWith("data:")) {
                before.add(line);
            }
            line = lines.poll(DEADLINE.toSeconds(), TimeUnit.SECONDS);
        }
        assertThat(line).as("the notification sent after the stream opened").isNotNull().contains("after-open");
        assertThat(before).as("the data sent on the stream before it")
                .anySatisfy(data -> assertThat(data).contains(McpSchema.METHOD_NOTIFICATION_TOOLS_LIST_CHANGED));
        // ends the session and its stream, so the reading thread ends with it
        rawHttp.delete("/mcp", Header.bearer(McpTestSettings.TOKEN), Header.session(sessionId));
    }

    /** The lines of the listening SSE stream of the session, read on their own thread; {@link #END} after the last. */
    private BlockingQueue<String> listen(int port, String sessionId) {
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        CompletableFuture<HttpResponse<Stream<String>>> response = http.sendAsync(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                        .header("Accept", "text/event-stream")
                        .header("Authorization", "Bearer " + McpTestSettings.TOKEN)
                        .header("mcp-session-id", sessionId)
                        .GET().build(), HttpResponse.BodyHandlers.ofLines());
        Thread.ofVirtual().start(() -> {
            try (Stream<String> body = response.get(DEADLINE.toSeconds(), TimeUnit.SECONDS).body()) {
                body.forEach(lines::add);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                lines.add("failure: " + failure);
            } catch (ExecutionException | TimeoutException | java.io.UncheckedIOException failure) {
                lines.add("failure: " + failure);
            } finally {
                lines.add(END);
            }
        });
        return lines;
    }
}
