// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.server.McpSyncServer;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.SharedResources;

/**
 * MCC-030: a client opens its listening stream ({@code GET /mcp}) on its own after {@code initialize}, and the server
 * sends {@code notifications/tools/list_changed} only to sessions that have one. A test session is handed to a test
 * only once the server has its listening stream, so the first change that the test makes reaches it however late the
 * stream opens; without that, a change made in that window was lost (the cause of a failed wait in MCC-004).
 */
@VeridgerKind("INT")
@McpServerTest
@ResourceLock(SharedResources.TOOLS_CHANGED)
class ListeningStreamReadinessTest {

    /** Far longer than the rest of an {@code initialize}, so the stream is surely not open when it returns. */
    private static final Duration LATE = Duration.ofSeconds(1);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0569")
    @Test
    @DisplayName("MCC-030: a session whose listening stream opens late is listening when it is handed to the test, so the first list change reaches it")
    void aLateListeningStreamIsOpenBeforeTheSessionIsUsed(ApplicationContext context) {
        BoundedStreamableServerTransportProvider transport = context
                .getBean(BoundedStreamableServerTransportProvider.class);
        try (McpSession late = McpSession.open(context, LATE)) {
            context.getBean(McpSyncServer.class).notifyToolsListChanged();

            assertThat(late.awaitListChange()).isNotEmpty();
            assertThat(late.sessionId()).hasValueSatisfying(id -> assertThat(transport.hasListeningStream(id)).isTrue());
        }
        assertThat(transport.hasListeningStream(null)).isFalse();
        assertThat(transport.hasListeningStream("no-such-session")).isFalse();
    }
}
