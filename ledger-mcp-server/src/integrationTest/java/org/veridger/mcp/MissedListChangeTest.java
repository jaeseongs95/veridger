// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.support.SseStream;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;

/**
 * MSC-03 over HTTP: a session that has not opened its listening stream ({@code GET /mcp}) when the tools change gets
 * {@code notifications/tools/list_changed} as soon as it opens the stream, before any later notification, so its tool
 * list does not stay stale until the next change.
 */
@VeridgerKind("INT")
@McpServerTest
@ResourceLock(SharedResources.TOOLS_CHANGED)
class MissedListChangeTest {

    private static final Duration DEADLINE = Duration.ofSeconds(30);
    private static final String END = SseStream.END;

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15)).build();

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0542")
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
        return SseStream.listen(http, port, sessionId, McpTestSettings.TOKEN, DEADLINE);
    }
}
