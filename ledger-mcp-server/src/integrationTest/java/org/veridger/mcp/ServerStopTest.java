// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.ProbeTools.Pong;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.tool.ToolAdapter;

/**
 * What stopping the server does to the agents that are connected. The server of this class is stopped by its test, so no other class
 * shares it.
 */
@VeridgerKind("INT")
@McpServerTest
@Import(ServerStopTest.HeldTool.class)
@TestPropertySource(properties = "ledger.test.context=server-stop")
@DirtiesContext
@ResourceLock(SharedResources.SERVER_START)
class ServerStopTest {

    /** Shorter than the 30 seconds that Spring gives a graceful shutdown: a stop that waits for an open request misses it. */
    private static final Duration DEADLINE = Duration.ofSeconds(20);

    /** A tool whose call runs until the test lets it end. */
    public static class HeldTool implements ToolAdapter {

        private final CountDownLatch begun = new CountDownLatch(1);
        private final CountDownLatch mayEnd = new CountDownLatch(1);

        @Override
        public String toolName() {
            return "probe_held";
        }

        @McpTool(name = "probe_held", description = "Answers when the test lets it.", generateOutputSchema = true)
        public Pong hold() throws InterruptedException {
            begun.countDown();
            return new Pong(mayEnd.await(DEADLINE.toSeconds(), TimeUnit.SECONDS) ? "ended" : "never let go");
        }
    }

    @Autowired
    private HeldTool held;

    @Autowired
    private BoundedStreamableServerTransportProvider transport;

    @Autowired
    private ConfigurableApplicationContext context;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10091")
    @Test
    @DisplayName("stopping the server ends the listening streams of the agents at once, lets a call that runs finish with its answer, and leaves the graceful shutdown no request to wait for")
    void aConnectedAgentDoesNotHoldTheStop(McpSession session) throws InterruptedException {
        String listening = session.sessionId().orElseThrow();
        assertThat(transport.hasListeningStream(listening)).isTrue();
        try {
            CompletableFuture<Pong> call = CompletableFuture
                    .supplyAsync(() -> session.ok("probe_held", new Calls.Nothing(), Pong.class));
            assertThat(held.begun.await(DEADLINE.toSeconds(), TimeUnit.SECONDS)).isTrue();

            CompletableFuture<Void> stop = CompletableFuture.runAsync(context::stop);
            Awaitility.await("the end of the listening stream").atMost(DEADLINE)
                    .until(() -> !transport.hasListeningStream(listening));
            assertThat(call).isNotDone();
            held.mayEnd.countDown();

            assertThat(call).succeedsWithin(DEADLINE).isEqualTo(new Pong("ended"));
            assertThat(stop).succeedsWithin(DEADLINE);
        } finally {
            held.mayEnd.countDown();
        }
    }
}
